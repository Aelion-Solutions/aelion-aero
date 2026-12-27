package com.aelion.aero.common.control;

import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.util.Strings;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Proxy auto-scale join queue: holds players waiting for a target group with 0 joinable servers
 * (e.g., scale-from-zero or rollout replacement) and dequeues them FIFO via
 * {@link ConnectionTactics} the instant a joinable backend registers or frees capacity.
 */
public final class JoinQueueService {

    /** Default TTL for in-flight transfer capacity reservations across concurrent flushes. */
    public static final long DEFAULT_RESERVATION_TTL_MS = 5_000L;
    private static final int MAX_GROUP_DISPLAY_LENGTH = 64;

    public enum RemovalReason {
        DISCONNECT,
        SERVER_SWITCH,
        LEAVE_COMMAND,
        TIMEOUT,
        SHUTDOWN
    }

    public enum EnqueueStatus {
        QUEUED,
        ALREADY_QUEUED,
        TRANSFERRED_IMMEDIATELY,
        DISABLED,
        QUEUE_FULL,
        INVALID
    }

    public static final class EnqueueResult {
        private final EnqueueStatus status;
        private final String group;
        private final int position;
        private final int maxQueueSize;

        private EnqueueResult(EnqueueStatus status, String group, int position, int maxQueueSize) {
            this.status = status;
            this.group = group;
            this.position = position;
            this.maxQueueSize = maxQueueSize;
        }

        public static EnqueueResult queued(String group, int position) {
            return new EnqueueResult(EnqueueStatus.QUEUED, group, position, 0);
        }

        public static EnqueueResult alreadyQueued(String group, int position) {
            return new EnqueueResult(EnqueueStatus.ALREADY_QUEUED, group, position, 0);
        }

        public static EnqueueResult transferredImmediately(String group) {
            return new EnqueueResult(EnqueueStatus.TRANSFERRED_IMMEDIATELY, group, 0, 0);
        }

        public static EnqueueResult disabled() {
            return new EnqueueResult(EnqueueStatus.DISABLED, "", 0, 0);
        }

        public static EnqueueResult full(int maxQueueSize) {
            return new EnqueueResult(EnqueueStatus.QUEUE_FULL, "", 0, maxQueueSize);
        }

        public static EnqueueResult invalid() {
            return new EnqueueResult(EnqueueStatus.INVALID, "", 0, 0);
        }

        public EnqueueStatus status() {
            return status;
        }

        public boolean isAccepted() {
            return status == EnqueueStatus.QUEUED
                    || status == EnqueueStatus.ALREADY_QUEUED
                    || status == EnqueueStatus.TRANSFERRED_IMMEDIATELY;
        }

        public boolean isQueued() {
            return status == EnqueueStatus.QUEUED || status == EnqueueStatus.ALREADY_QUEUED;
        }

        public String group() {
            return group;
        }

        public int position() {
            return position;
        }

        public int maxQueueSize() {
            return maxQueueSize;
        }
    }

    public static final class QueuePosition {
        private final String group;
        private final int position;
        private final int groupSize;
        private final long remainingSeconds;

        public QueuePosition(String group, int position, int groupSize, long remainingSeconds) {
            this.group = group;
            this.position = position;
            this.groupSize = groupSize;
            this.remainingSeconds = remainingSeconds;
        }

        public String group() {
            return group;
        }

        public int position() {
            return position;
        }

        public int groupSize() {
            return groupSize;
        }

        public long remainingSeconds() {
            return remainingSeconds;
        }
    }

    /**
     * Platform bridge for Velocity / Bungee (and tests).
     */
    public interface Bridge {
        boolean isPlayerOnline(UUID playerId);

        boolean transferPlayer(UUID playerId, String serverName);

        void sendActionBar(UUID playerId, String text);

        void sendChat(UUID playerId, String legacyText);

        /**
         * Return currently registered, non-draining, effectively joinable candidates for
         * {@code groupKey}, with {@code virtualAdded} counts already added to live player counts.
         */
        List<ConnectionTactics.Candidate> joinableCandidatesForGroup(
                String groupKey,
                Map<String, Integer> virtualAdded
        );

        /**
         * Resolve {@code groupKey} to its canonical group key (e.g., panel {@code groupId}) so
         * callers passing {@code groupId} and {@code groupName} share a single FIFO deque, or
         * return {@code null} when {@code groupKey} does not match any known fleet/registry group.
         */
        default String resolveCanonicalGroupKey(String groupKey) {
            return Strings.isBlank(groupKey) ? null : groupKey.trim();
        }

        /**
         * Optional human-friendly display name for {@code groupKey}.
         */
        default String resolveDisplayGroupName(String groupKey) {
            return Strings.isBlank(groupKey) ? "" : groupKey.trim();
        }
    }

    private static final class QueueEntry {
        final UUID playerId;
        final String canonicalGroup;
        final String displayGroup;
        final String normalizedGroup;
        final long enqueuedAtMs;
        final long expiresAtMs;
        long lastActionBarAtMs;

        QueueEntry(
                UUID playerId,
                String canonicalGroup,
                String displayGroup,
                String normalizedGroup,
                long enqueuedAtMs,
                long expiresAtMs
        ) {
            this.playerId = playerId;
            this.canonicalGroup = canonicalGroup;
            this.displayGroup = displayGroup;
            this.normalizedGroup = normalizedGroup;
            this.enqueuedAtMs = enqueuedAtMs;
            this.expiresAtMs = expiresAtMs;
            this.lastActionBarAtMs = 0L;
        }
    }

    private static final class InFlightReservation {
        final UUID playerId;
        final String sanitizedServer;
        final long expiresAtMs;

        InFlightReservation(UUID playerId, String sanitizedServer, long expiresAtMs) {
            this.playerId = playerId;
            this.sanitizedServer = sanitizedServer;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private static final class PendingTransfer {
        final UUID playerId;
        final String group;
        final String targetServer;
        final String sanitizedServer;

        PendingTransfer(UUID playerId, String group, String targetServer, String sanitizedServer) {
            this.playerId = playerId;
            this.group = group;
            this.targetServer = targetServer;
            this.sanitizedServer = sanitizedServer;
        }
    }

    private static final class ActionBarNotice {
        final UUID playerId;
        final String text;

        ActionBarNotice(UUID playerId, String text) {
            this.playerId = playerId;
            this.text = text;
        }
    }

    private static final class ChatNotice {
        final UUID playerId;
        final String text;

        ChatNotice(UUID playerId, String text) {
            this.playerId = playerId;
            this.text = text;
        }
    }

    private final Supplier<AeroConfig.JoinQueueConfig> configSupplier;
    private final Bridge bridge;
    private final LongSupplier clockMs;
    private final Random random;
    private final long reservationTtlMs;
    private final ConnectionTactics.RoundRobinState roundRobin = new ConnectionTactics.RoundRobinState();

    private final Object lock = new Object();
    private final Map<String, Deque<QueueEntry>> queuesByGroup = new LinkedHashMap<String, Deque<QueueEntry>>();
    private final Map<UUID, QueueEntry> byPlayer = new HashMap<UUID, QueueEntry>();
    private final Map<UUID, InFlightReservation> inFlightByPlayer = new HashMap<UUID, InFlightReservation>();

    public JoinQueueService(Supplier<AeroConfig.JoinQueueConfig> configSupplier, Bridge bridge) {
        this(configSupplier, bridge, System::currentTimeMillis, null, DEFAULT_RESERVATION_TTL_MS);
    }

    public JoinQueueService(
            Supplier<AeroConfig.JoinQueueConfig> configSupplier,
            Bridge bridge,
            LongSupplier clockMs,
            Random random
    ) {
        this(configSupplier, bridge, clockMs, random, DEFAULT_RESERVATION_TTL_MS);
    }

    public JoinQueueService(
            Supplier<AeroConfig.JoinQueueConfig> configSupplier,
            Bridge bridge,
            LongSupplier clockMs,
            Random random,
            long reservationTtlMs
    ) {
        this.configSupplier = configSupplier;
        this.bridge = bridge;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.random = random;
        this.reservationTtlMs = Math.max(250L, reservationTtlMs);
    }

    public static String formatActionBar(String group, int position) {
        String safe = Strings.sanitizePlainChat(group, MAX_GROUP_DISPLAY_LENGTH);
        return "Queued for " + safe + " (#" + position + ") — waiting for server...";
    }

    public boolean isEnabled() {
        return currentConfig().enabled();
    }

    /**
     * Enqueue {@code playerId} for {@code groupKey}. If a joinable server is already available,
     * transfers immediately; otherwise holds the player FIFO up to {@code maxWaitSeconds}.
     */
    public EnqueueResult enqueue(UUID playerId, String groupKey) {
        AeroConfig.JoinQueueConfig cfg = currentConfig();
        if (!cfg.enabled()) {
            return EnqueueResult.disabled();
        }
        if (playerId == null || Strings.isBlank(groupKey)) {
            return EnqueueResult.invalid();
        }
        if (bridge != null && !bridge.isPlayerOnline(playerId)) {
            return EnqueueResult.invalid();
        }

        String canonicalGroup = resolveCanonicalGroup(groupKey);
        if (Strings.isBlank(canonicalGroup)) {
            return EnqueueResult.invalid();
        }
        String normGroup = normalizeGroup(canonicalGroup);
        if (normGroup.isEmpty()) {
            return EnqueueResult.invalid();
        }
        String rawDisplay = bridge != null ? bridge.resolveDisplayGroupName(groupKey) : groupKey.trim();
        String displayGroup = Strings.sanitizePlainChat(
                Strings.isBlank(rawDisplay) ? canonicalGroup : rawDisplay,
                MAX_GROUP_DISPLAY_LENGTH);
        if (displayGroup.isEmpty()) {
            displayGroup = Strings.sanitizePlainChat(canonicalGroup, MAX_GROUP_DISPLAY_LENGTH);
        }

        long now = clockMs.getAsLong();
        boolean alreadyInSameGroup = false;
        int position;

        synchronized (lock) {
            QueueEntry existing = byPlayer.get(playerId);
            if (existing != null) {
                if (existing.normalizedGroup.equals(normGroup)) {
                    alreadyInSameGroup = true;
                    position = positionLocked(normGroup, playerId);
                    displayGroup = existing.displayGroup;
                } else {
                    Deque<QueueEntry> targetDeque = queuesByGroup.get(normGroup);
                    int targetSize = targetDeque == null ? 0 : targetDeque.size();
                    if (targetSize >= cfg.maxPerGroupSize()) {
                        return EnqueueResult.full(cfg.maxPerGroupSize());
                    }
                    removeLocked(playerId);
                    if (byPlayer.size() >= cfg.maxQueueSize()) {
                        return EnqueueResult.full(cfg.maxQueueSize());
                    }
                    QueueEntry created = new QueueEntry(
                            playerId, canonicalGroup, displayGroup, normGroup,
                            now, now + cfg.maxWaitSeconds() * 1000L);
                    created.lastActionBarAtMs = now;
                    enqueueLocked(created);
                    position = positionLocked(normGroup, playerId);
                }
            } else {
                if (byPlayer.size() >= cfg.maxQueueSize()) {
                    return EnqueueResult.full(cfg.maxQueueSize());
                }
                Deque<QueueEntry> targetDeque = queuesByGroup.get(normGroup);
                if (targetDeque != null && targetDeque.size() >= cfg.maxPerGroupSize()) {
                    return EnqueueResult.full(cfg.maxPerGroupSize());
                }
                QueueEntry created = new QueueEntry(
                        playerId, canonicalGroup, displayGroup, normGroup,
                        now, now + cfg.maxWaitSeconds() * 1000L);
                created.lastActionBarAtMs = now;
                enqueueLocked(created);
                position = positionLocked(normGroup, playerId);
            }
        }

        // Attempt an immediate flush in case a backend became joinable concurrently.
        if (flushGroup(canonicalGroup) > 0 && !isQueued(playerId)) {
            return EnqueueResult.transferredImmediately(displayGroup);
        }

        if (bridge != null && !alreadyInSameGroup) {
            QueuePosition currentPos = positionOf(playerId);
            if (currentPos != null) {
                position = currentPos.position();
                bridge.sendActionBar(playerId, formatActionBar(currentPos.group(), position));
            }
        }
        return alreadyInSameGroup
                ? EnqueueResult.alreadyQueued(displayGroup, position)
                : EnqueueResult.queued(displayGroup, position);
    }

    /**
     * Hook invoked by {@code BackendRegistryService.apply()} the instant backends change.
     * Dequeues waiting players FIFO across all active groups with newly joinable capacity.
     *
     * @return total number of queued players dispatched for transfer
     */
    public int onBackendsUpdated() {
        List<String> groups;
        synchronized (lock) {
            if (queuesByGroup.isEmpty()) {
                return 0;
            }
            groups = new ArrayList<String>(queuesByGroup.size());
            for (Deque<QueueEntry> deque : queuesByGroup.values()) {
                QueueEntry head = deque.peekFirst();
                if (head != null) {
                    groups.add(head.canonicalGroup);
                }
            }
        }
        int total = 0;
        for (String group : groups) {
            total += flushGroup(group);
        }
        return total;
    }

    /**
     * Notify that a previously transferred player completed connecting to a backend (or disconnected),
     * releasing their in-flight capacity reservation immediately.
     */
    public void releaseInFlightReservation(UUID playerId) {
        if (playerId == null) {
            return;
        }
        synchronized (lock) {
            inFlightByPlayer.remove(playerId);
        }
    }

    /**
     * Dequeue FIFO players waiting for {@code groupKey} into currently joinable servers,
     * distributing evenly via {@link ConnectionTactics} while preserving cross-flush in-flight
     * capacity reservations and evicting expired heads inline without blocking valid waiters.
     */
    public int flushGroup(String groupKey) {
        if (bridge == null || Strings.isBlank(groupKey)) {
            return 0;
        }
        String canonical = resolveCanonicalGroup(groupKey);
        String normGroup = normalizeGroup(Strings.isBlank(canonical) ? groupKey : canonical);
        if (normGroup.isEmpty()) {
            return 0;
        }
        List<PendingTransfer> transfers = new ArrayList<PendingTransfer>();
        List<ChatNotice> timeoutNotices = new ArrayList<ChatNotice>();

        synchronized (lock) {
            long now = clockMs.getAsLong();
            pruneExpiredReservationsLocked(now);
            Deque<QueueEntry> deque = queuesByGroup.get(normGroup);
            if (deque == null || deque.isEmpty()) {
                return 0;
            }
            Map<String, Integer> virtualAdded = snapshotInFlightCountsLocked();

            while (!deque.isEmpty()) {
                QueueEntry head = deque.peekFirst();
                if (head == null) {
                    break;
                }
                if (!bridge.isPlayerOnline(head.playerId)) {
                    deque.pollFirst();
                    byPlayer.remove(head.playerId);
                    continue;
                }
                if (now >= head.expiresAtMs) {
                    // Pop and expire inline so an expired head never stalls valid waiters behind it.
                    deque.pollFirst();
                    byPlayer.remove(head.playerId);
                    timeoutNotices.add(new ChatNotice(
                            head.playerId,
                            "§eQueue for §f" + head.displayGroup
                                    + "§e timed out — no server became available."));
                    continue;
                }
                List<ConnectionTactics.Candidate> candidates =
                        bridge.joinableCandidatesForGroup(head.canonicalGroup, virtualAdded);
                ConnectionTactics.Candidate picked = pickJoinableCandidate(candidates, head.canonicalGroup);
                if (picked == null) {
                    break;
                }
                deque.pollFirst();
                byPlayer.remove(head.playerId);
                String targetName = picked.name();
                String key = sanitizeServer(targetName);
                Integer prev = virtualAdded.get(key);
                virtualAdded.put(key, Integer.valueOf((prev == null ? 0 : prev.intValue()) + 1));
                // Hold capacity reservation under lock until transfer completes or TTL expires.
                inFlightByPlayer.put(
                        head.playerId,
                        new InFlightReservation(head.playerId, key, now + reservationTtlMs));
                transfers.add(new PendingTransfer(head.playerId, head.displayGroup, targetName, key));
            }
            if (deque.isEmpty()) {
                queuesByGroup.remove(normGroup);
            }
        }

        for (ChatNotice notice : timeoutNotices) {
            try {
                bridge.sendChat(notice.playerId, notice.text);
            } catch (RuntimeException ignored) {
                // best effort
            }
        }

        int transferred = 0;
        for (PendingTransfer transfer : transfers) {
            boolean ok = false;
            try {
                ok = bridge.transferPlayer(transfer.playerId, transfer.targetServer);
            } catch (RuntimeException ignored) {
                ok = false;
            }
            if (ok) {
                transferred++;
            } else {
                releaseInFlightReservation(transfer.playerId);
            }
        }
        return transferred;
    }

    /**
     * Periodic tick: expires timed-out entries, cleans offline players, opportunistically flushes
     * groups whose servers freed capacity, and sends ActionBar updates at {@code actionbarIntervalMs}.
     */
    public void tick() {
        AeroConfig.JoinQueueConfig cfg = currentConfig();
        long now = clockMs.getAsLong();
        long intervalMs = cfg.actionbarIntervalMs();
        List<ChatNotice> timeoutNotices = new ArrayList<ChatNotice>();
        List<String> groupsToFlush = new ArrayList<String>();

        synchronized (lock) {
            pruneExpiredReservationsLocked(now);
            if (queuesByGroup.isEmpty()) {
                return;
            }
            Iterator<Map.Entry<String, Deque<QueueEntry>>> groupIt = queuesByGroup.entrySet().iterator();
            while (groupIt.hasNext()) {
                Map.Entry<String, Deque<QueueEntry>> mapEntry = groupIt.next();
                Deque<QueueEntry> deque = mapEntry.getValue();
                Iterator<QueueEntry> it = deque.iterator();
                while (it.hasNext()) {
                    QueueEntry entry = it.next();
                    if (bridge != null && !bridge.isPlayerOnline(entry.playerId)) {
                        it.remove();
                        byPlayer.remove(entry.playerId);
                        continue;
                    }
                    if (now >= entry.expiresAtMs) {
                        it.remove();
                        byPlayer.remove(entry.playerId);
                        timeoutNotices.add(new ChatNotice(
                                entry.playerId,
                                "§eQueue for §f" + entry.displayGroup
                                        + "§e timed out — no server became available."));
                    }
                }
                if (deque.isEmpty()) {
                    groupIt.remove();
                } else {
                    QueueEntry head = deque.peekFirst();
                    if (head != null) {
                        groupsToFlush.add(head.canonicalGroup);
                    }
                }
            }
        }

        if (bridge != null) {
            for (ChatNotice notice : timeoutNotices) {
                try {
                    bridge.sendChat(notice.playerId, notice.text);
                } catch (RuntimeException ignored) {
                    // best effort
                }
            }
        }

        for (String group : groupsToFlush) {
            flushGroup(group);
        }

        // Send periodic ActionBar updates for still-waiting players.
        List<ActionBarNotice> actionBars = new ArrayList<ActionBarNotice>();
        synchronized (lock) {
            for (Deque<QueueEntry> deque : queuesByGroup.values()) {
                int pos = 1;
                for (QueueEntry entry : deque) {
                    if (now - entry.lastActionBarAtMs >= intervalMs) {
                        entry.lastActionBarAtMs = now;
                        actionBars.add(new ActionBarNotice(
                                entry.playerId,
                                formatActionBar(entry.displayGroup, pos)));
                    }
                    pos++;
                }
            }
        }

        if (bridge != null) {
            for (ActionBarNotice bar : actionBars) {
                try {
                    bridge.sendActionBar(bar.playerId, bar.text);
                } catch (RuntimeException ignored) {
                    // best effort
                }
            }
        }
    }

    /**
     * Remove a player from whichever queue they are in and release any in-flight reservation.
     *
     * @return group name the player was removed from, or {@code null} if not queued
     */
    public String removePlayer(UUID playerId, RemovalReason reason) {
        if (playerId == null) {
            return null;
        }
        QueueEntry removed;
        synchronized (lock) {
            inFlightByPlayer.remove(playerId);
            removed = removeLocked(playerId);
        }
        if (removed == null) {
            return null;
        }
        if (reason == RemovalReason.SERVER_SWITCH && bridge != null && bridge.isPlayerOnline(playerId)) {
            try {
                bridge.sendChat(playerId, "§7Removed from queue for §f" + removed.displayGroup + "§7.");
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        return removed.displayGroup;
    }

    public boolean isQueued(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        synchronized (lock) {
            return byPlayer.containsKey(playerId);
        }
    }

    public QueuePosition positionOf(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        long now = clockMs.getAsLong();
        synchronized (lock) {
            QueueEntry entry = byPlayer.get(playerId);
            if (entry == null) {
                return null;
            }
            Deque<QueueEntry> deque = queuesByGroup.get(entry.normalizedGroup);
            if (deque == null) {
                return null;
            }
            int pos = positionLocked(entry.normalizedGroup, playerId);
            long remMs = Math.max(0L, entry.expiresAtMs - now);
            return new QueuePosition(entry.displayGroup, pos, deque.size(), (remMs + 999L) / 1000L);
        }
    }

    public int totalQueued() {
        synchronized (lock) {
            return byPlayer.size();
        }
    }

    public int queuedCountForGroup(String groupKey) {
        if (Strings.isBlank(groupKey)) {
            return 0;
        }
        String canonical = resolveCanonicalGroup(groupKey);
        String norm = normalizeGroup(Strings.isBlank(canonical) ? groupKey : canonical);
        synchronized (lock) {
            Deque<QueueEntry> deque = queuesByGroup.get(norm);
            return deque == null ? 0 : deque.size();
        }
    }

    public int activeGroupCount() {
        synchronized (lock) {
            return queuesByGroup.size();
        }
    }

    public void clear() {
        synchronized (lock) {
            queuesByGroup.clear();
            byPlayer.clear();
            inFlightByPlayer.clear();
        }
    }

    private String resolveCanonicalGroup(String groupKey) {
        if (Strings.isBlank(groupKey)) {
            return null;
        }
        if (bridge == null) {
            return groupKey.trim();
        }
        String canonical = bridge.resolveCanonicalGroupKey(groupKey.trim());
        return Strings.isBlank(canonical) ? null : canonical.trim();
    }

    private void pruneExpiredReservationsLocked(long now) {
        if (inFlightByPlayer.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, InFlightReservation>> it = inFlightByPlayer.entrySet().iterator();
        while (it.hasNext()) {
            InFlightReservation res = it.next().getValue();
            if (res == null || now >= res.expiresAtMs) {
                it.remove();
            }
        }
    }

    private Map<String, Integer> snapshotInFlightCountsLocked() {
        Map<String, Integer> counts = new HashMap<String, Integer>();
        for (InFlightReservation res : inFlightByPlayer.values()) {
            if (res != null && !res.sanitizedServer.isEmpty()) {
                Integer prev = counts.get(res.sanitizedServer);
                counts.put(res.sanitizedServer, Integer.valueOf((prev == null ? 0 : prev.intValue()) + 1));
            }
        }
        return counts;
    }

    private ConnectionTactics.Candidate pickJoinableCandidate(
            List<ConnectionTactics.Candidate> candidates,
            String groupKey
    ) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        List<ConnectionTactics.Candidate> eligible = new ArrayList<ConnectionTactics.Candidate>();
        String strategy = "balance";
        for (ConnectionTactics.Candidate c : candidates) {
            if (c == null || Strings.isBlank(c.name())) {
                continue;
            }
            boolean joinable = !c.hasJoinable() || c.joinable();
            boolean hasCapacity = c.maxPlayers() <= 0 || c.currentPlayers() < c.maxPlayers();
            if (!joinable || !hasCapacity) {
                continue;
            }
            eligible.add(c);
            if (Strings.isNotBlank(c.playerDistribution())) {
                strategy = c.playerDistribution();
            }
        }
        if (eligible.isEmpty()) {
            return null;
        }
        Random rng = random != null ? random : ThreadLocalRandom.current();
        return ConnectionTactics.pickMember(eligible, strategy, groupKey, roundRobin, rng);
    }

    private void enqueueLocked(QueueEntry entry) {
        Deque<QueueEntry> deque = queuesByGroup.get(entry.normalizedGroup);
        if (deque == null) {
            deque = new ArrayDeque<QueueEntry>();
            queuesByGroup.put(entry.normalizedGroup, deque);
        }
        deque.addLast(entry);
        byPlayer.put(entry.playerId, entry);
    }

    private QueueEntry removeLocked(UUID playerId) {
        QueueEntry entry = byPlayer.remove(playerId);
        if (entry == null) {
            return null;
        }
        Deque<QueueEntry> deque = queuesByGroup.get(entry.normalizedGroup);
        if (deque != null) {
            deque.remove(entry);
            if (deque.isEmpty()) {
                queuesByGroup.remove(entry.normalizedGroup);
            }
        }
        return entry;
    }

    private int positionLocked(String normalizedGroup, UUID playerId) {
        Deque<QueueEntry> deque = queuesByGroup.get(normalizedGroup);
        if (deque == null) {
            return 0;
        }
        int pos = 1;
        for (QueueEntry entry : deque) {
            if (entry.playerId.equals(playerId)) {
                return pos;
            }
            pos++;
        }
        return 0;
    }

    private AeroConfig.JoinQueueConfig currentConfig() {
        AeroConfig.JoinQueueConfig cfg = configSupplier == null ? null : configSupplier.get();
        return cfg == null ? AeroConfig.JoinQueueConfig.defaults() : cfg;
    }

    private static String normalizeGroup(String groupKey) {
        return groupKey == null ? "" : groupKey.trim().toLowerCase(Locale.ROOT);
    }

    private static String sanitizeServer(String name) {
        if (name == null) {
            return "";
        }
        return name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "");
    }
}
