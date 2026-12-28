package com.aelion.aero.common.control;

import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.util.Strings;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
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

        /**
         * Start connecting the player, whose slot the queue already holds. Report a failure after
         * this returned {@code true} to {@link SlotReservations#failed}.
         */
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

        /**
         * Name of the backend the player is on, or {@code null} while they are not on one.
         */
        default String currentServer(UUID playerId) {
            return null;
        }

        /**
         * Player limit of the biggest backend in the group, or {@code 0} if that is not known.
         */
        default int largestServerInGroup(String groupKey) {
            return 0;
        }
    }

    /** One place in the queue: a single player, or a party that has to stay together. */
    private static final class QueueEntry {
        /** The leader comes first. */
        final List<UUID> players;
        final String canonicalGroup;
        final String displayGroup;
        final String normalizedGroup;
        final long enqueuedAtMs;
        final long expiresAtMs;
        long lastActionBarAtMs;
        /** Until when smaller entries may pass this party, or 0 if it was not passed yet. */
        long passableUntilMs;

        QueueEntry(
                Collection<UUID> players,
                String canonicalGroup,
                String displayGroup,
                String normalizedGroup,
                long enqueuedAtMs,
                long expiresAtMs
        ) {
            this.players = new ArrayList<UUID>(players);
            this.canonicalGroup = canonicalGroup;
            this.displayGroup = displayGroup;
            this.normalizedGroup = normalizedGroup;
            this.enqueuedAtMs = enqueuedAtMs;
            this.expiresAtMs = expiresAtMs;
            this.lastActionBarAtMs = 0L;
        }

        UUID leader() {
            return players.get(0);
        }

        boolean isParty() {
            return players.size() > 1;
        }
    }

    private static final class PendingTransfer {
        final UUID playerId;
        final String group;
        final String targetServer;

        PendingTransfer(UUID playerId, String group, String targetServer) {
            this.playerId = playerId;
            this.group = group;
            this.targetServer = targetServer;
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
    private final SlotReservations reservations;
    private final ConnectionTactics.RoundRobinState roundRobin = new ConnectionTactics.RoundRobinState();

    private final Object lock = new Object();
    private final Map<String, Deque<QueueEntry>> queuesByGroup = new LinkedHashMap<String, Deque<QueueEntry>>();
    private final Map<UUID, QueueEntry> byPlayer = new HashMap<UUID, QueueEntry>();

    public JoinQueueService(
            Supplier<AeroConfig.JoinQueueConfig> configSupplier,
            Bridge bridge,
            SlotReservations reservations
    ) {
        this(configSupplier, bridge, System::currentTimeMillis, null, reservations);
    }

    public JoinQueueService(
            Supplier<AeroConfig.JoinQueueConfig> configSupplier,
            Bridge bridge,
            LongSupplier clockMs,
            Random random
    ) {
        this(configSupplier, bridge, clockMs, random,
                new SlotReservations(clockMs, SlotReservations.DEFAULT_TTL_MS));
    }

    public JoinQueueService(
            Supplier<AeroConfig.JoinQueueConfig> configSupplier,
            Bridge bridge,
            LongSupplier clockMs,
            Random random,
            SlotReservations reservations
    ) {
        this.configSupplier = configSupplier;
        this.bridge = bridge;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.random = random;
        this.reservations = reservations;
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
        return playerId == null
                ? EnqueueResult.invalid()
                : enqueueTogether(Collections.singletonList(playerId), groupKey);
    }

    /**
     * Enqueue players as one entry that only leaves the queue when a single server has room for all
     * of them. The first player leads the entry: it is dropped when that player leaves the queue,
     * while it only shrinks when another one does.
     */
    public EnqueueResult enqueueTogether(Collection<UUID> players, String groupKey) {
        AeroConfig.JoinQueueConfig cfg = currentConfig();
        if (!cfg.enabled()) {
            return EnqueueResult.disabled();
        }
        if (players == null || Strings.isBlank(groupKey)) {
            return EnqueueResult.invalid();
        }
        Set<UUID> online = new LinkedHashSet<UUID>();
        for (UUID player : players) {
            if (player != null && (bridge == null || bridge.isPlayerOnline(player))) {
                online.add(player);
            }
        }
        if (online.isEmpty()) {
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
        UUID leader = online.iterator().next();
        List<ChatNotice> notices = new ArrayList<ChatNotice>();
        boolean alreadyInSameGroup;
        int position;

        synchronized (lock) {
            QueueEntry existing = byPlayer.get(leader);
            alreadyInSameGroup = existing != null
                    && existing.normalizedGroup.equals(normGroup)
                    && (online.size() == 1 || new HashSet<UUID>(existing.players).equals(online));
            if (alreadyInSameGroup) {
                displayGroup = existing.displayGroup;
            } else {
                int queuedHere = 0;
                int queuedAnywhere = 0;
                for (UUID player : online) {
                    QueueEntry previous = byPlayer.get(player);
                    if (previous != null) {
                        queuedAnywhere++;
                        if (previous.normalizedGroup.equals(normGroup)) {
                            queuedHere++;
                        }
                    }
                }
                if (playersInGroupLocked(normGroup) - queuedHere + online.size() > cfg.maxPerGroupSize()) {
                    return EnqueueResult.full(cfg.maxPerGroupSize());
                }
                if (byPlayer.size() - queuedAnywhere + online.size() > cfg.maxQueueSize()) {
                    return EnqueueResult.full(cfg.maxQueueSize());
                }
                for (UUID player : online) {
                    QueueEntry previous = removeLocked(player);
                    if (previous != null && previous.leader().equals(player)) {
                        for (UUID member : previous.players) {
                            if (!online.contains(member)) {
                                notices.add(removedNotice(member, previous));
                            }
                        }
                    }
                }
                QueueEntry created = new QueueEntry(
                        online, canonicalGroup, displayGroup, normGroup,
                        now, now + cfg.maxWaitSeconds() * 1000L);
                created.lastActionBarAtMs = now;
                enqueueLocked(created);
            }
            position = positionLocked(normGroup, leader);
        }

        sendNotices(notices);

        // Attempt an immediate flush in case a backend became joinable concurrently.
        if (flushGroup(canonicalGroup) > 0 && !isQueued(leader)) {
            return EnqueueResult.transferredImmediately(displayGroup);
        }

        if (bridge != null && !alreadyInSameGroup) {
            QueuePosition currentPos = positionOf(leader);
            if (currentPos != null) {
                position = currentPos.position();
                for (UUID player : online) {
                    bridge.sendActionBar(player, formatActionBar(currentPos.group(), position));
                }
            }
        }
        return alreadyInSameGroup
                ? EnqueueResult.alreadyQueued(displayGroup, position)
                : EnqueueResult.queued(displayGroup, position);
    }

    /**
     * Whether free slots of the group are being kept for a waiting party, so nobody may take them
     * without queueing.
     */
    public boolean holdsSlotsForParty(String groupKey) {
        String canonical = resolveCanonicalGroup(groupKey);
        if (Strings.isBlank(canonical)) {
            return false;
        }
        synchronized (lock) {
            Deque<QueueEntry> deque = queuesByGroup.get(normalizeGroup(canonical));
            if (deque != null) {
                long now = clockMs.getAsLong();
                for (QueueEntry entry : deque) {
                    if (entry.passableUntilMs > 0L && now >= entry.passableUntilMs && now < entry.expiresAtMs) {
                        return true;
                    }
                }
            }
            return false;
        }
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
        List<ChatNotice> notices = new ArrayList<ChatNotice>();

        synchronized (lock) {
            long now = clockMs.getAsLong();
            Deque<QueueEntry> deque = queuesByGroup.get(normGroup);
            if (deque == null || deque.isEmpty()) {
                return 0;
            }

            long partyPassMs = currentConfig().partyPassSeconds() * 1000L;
            // Copied because dropping an entry changes the deque.
            for (QueueEntry entry : new ArrayList<QueueEntry>(deque)) {
                if (!dropOfflineLocked(entry, notices)) {
                    continue;
                }
                if (now >= entry.expiresAtMs) {
                    // Expire inline so an expired entry never stalls valid waiters behind it.
                    dropEntryLocked(entry);
                    notices.addAll(timeoutNotices(entry));
                    continue;
                }
                String targetName = reservations.reserve(
                        entry.players,
                        held -> pickServer(entry, held));
                if (targetName != null) {
                    dropEntryLocked(entry);
                    for (UUID player : entry.players) {
                        transfers.add(new PendingTransfer(player, entry.displayGroup, targetName));
                    }
                    continue;
                }
                int largest = bridge.largestServerInGroup(entry.canonicalGroup);
                if (entry.isParty() && largest > 0 && entry.players.size() > largest) {
                    dropEntryLocked(entry);
                    for (UUID player : entry.players) {
                        notices.add(new ChatNotice(player,
                                "§eYour party is too big for §f" + entry.displayGroup + "§e."));
                    }
                    continue;
                }
                List<ConnectionTactics.Candidate> open =
                        bridge.joinableCandidatesForGroup(entry.canonicalGroup, reservations.counts());
                if (open.isEmpty()) {
                    break;
                }
                if (allAreOnEvery(open, entry.players)) {
                    // They wait for another server than the one they are on, so nobody is in their way.
                    entry.passableUntilMs = 0L;
                    continue;
                }
                // The party does not fit yet. Let smaller entries pass for a while, then keep free
                // slots for it.
                if (entry.passableUntilMs == 0L) {
                    entry.passableUntilMs = now + partyPassMs;
                }
                if (now >= entry.passableUntilMs) {
                    break;
                }
            }
            if (deque.isEmpty()) {
                queuesByGroup.remove(normGroup);
            }
        }

        sendNotices(notices);

        int transferred = 0;
        for (PendingTransfer transfer : transfers) {
            if (isOn(transfer.playerId, transfer.targetServer)) {
                reservations.arrived(transfer.playerId, transfer.targetServer);
                continue;
            }
            boolean ok = false;
            try {
                ok = bridge.transferPlayer(transfer.playerId, transfer.targetServer);
            } catch (RuntimeException ignored) {
                ok = false;
            }
            if (ok) {
                transferred++;
            } else {
                reservations.failed(transfer.playerId, transfer.targetServer);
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
        List<ChatNotice> notices = new ArrayList<ChatNotice>();
        List<String> groupsToFlush = new ArrayList<String>();

        synchronized (lock) {
            if (queuesByGroup.isEmpty()) {
                return;
            }
            for (Deque<QueueEntry> deque : new ArrayList<Deque<QueueEntry>>(queuesByGroup.values())) {
                for (QueueEntry entry : new ArrayList<QueueEntry>(deque)) {
                    if (dropOfflineLocked(entry, notices) && now >= entry.expiresAtMs) {
                        dropEntryLocked(entry);
                        notices.addAll(timeoutNotices(entry));
                    }
                }
                QueueEntry head = deque.peekFirst();
                if (head != null) {
                    groupsToFlush.add(head.canonicalGroup);
                }
            }
        }

        sendNotices(notices);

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
                        for (UUID player : entry.players) {
                            actionBars.add(new ActionBarNotice(
                                    player,
                                    formatActionBar(entry.displayGroup, pos)));
                        }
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
     * Remove a player from whichever queue they are in. If they lead a party, the whole party leaves.
     *
     * @return group name the player was removed from, or {@code null} if not queued
     */
    public String removePlayer(UUID playerId, RemovalReason reason) {
        if (playerId == null) {
            return null;
        }
        QueueEntry removed;
        List<ChatNotice> notices = new ArrayList<ChatNotice>();
        synchronized (lock) {
            removed = removeLocked(playerId);
        }
        if (removed == null) {
            return null;
        }
        if (reason == RemovalReason.SERVER_SWITCH && bridge != null && bridge.isPlayerOnline(playerId)) {
            notices.add(removedNotice(playerId, removed));
        }
        if (removed.leader().equals(playerId)) {
            for (UUID member : removed.players) {
                if (!member.equals(playerId)) {
                    notices.add(removedNotice(member, removed));
                }
            }
        }
        sendNotices(notices);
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
            return deque == null ? 0 : playersInGroupLocked(norm);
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
        }
    }

    String resolveCanonicalGroup(String groupKey) {
        if (Strings.isBlank(groupKey)) {
            return null;
        }
        if (bridge == null) {
            return groupKey.trim();
        }
        String canonical = bridge.resolveCanonicalGroupKey(groupKey.trim());
        return Strings.isBlank(canonical) ? null : canonical.trim();
    }

    private String pickServer(QueueEntry entry, Map<String, Integer> heldSlots) {
        List<ConnectionTactics.Candidate> candidates = ConnectionTactics.withRoomFor(
                entry.players,
                bridge.joinableCandidatesForGroup(entry.canonicalGroup, heldSlots),
                bridge::currentServer);
        ConnectionTactics.Candidate picked = pickJoinableCandidate(candidates, entry.canonicalGroup);
        return picked == null ? null : picked.name();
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
        for (UUID player : entry.players) {
            byPlayer.put(player, entry);
        }
    }

    /** Takes one player out of the queue, or the whole entry if they lead it. */
    private QueueEntry removeLocked(UUID playerId) {
        QueueEntry entry = byPlayer.get(playerId);
        if (entry == null) {
            return null;
        }
        if (entry.leader().equals(playerId)) {
            dropEntryLocked(entry);
        } else {
            entry.players.remove(playerId);
            byPlayer.remove(playerId);
        }
        return entry;
    }

    private void dropEntryLocked(QueueEntry entry) {
        for (UUID player : entry.players) {
            byPlayer.remove(player);
        }
        Deque<QueueEntry> deque = queuesByGroup.get(entry.normalizedGroup);
        if (deque != null) {
            deque.remove(entry);
            if (deque.isEmpty()) {
                queuesByGroup.remove(entry.normalizedGroup);
            }
        }
    }

    /**
     * Takes players who went offline out of the entry.
     *
     * @return {@code false} if the entry left the queue because its leader is gone
     */
    private boolean dropOfflineLocked(QueueEntry entry, List<ChatNotice> notices) {
        if (bridge == null) {
            return true;
        }
        for (UUID player : new ArrayList<UUID>(entry.players)) {
            if (bridge.isPlayerOnline(player)) {
                continue;
            }
            removeLocked(player);
            if (entry.leader().equals(player)) {
                for (UUID member : entry.players) {
                    if (!member.equals(player)) {
                        notices.add(removedNotice(member, entry));
                    }
                }
                return false;
            }
        }
        return true;
    }

    private static ChatNotice removedNotice(UUID player, QueueEntry entry) {
        return new ChatNotice(player, "§7Removed from queue for §f" + entry.displayGroup + "§7.");
    }

    private static List<ChatNotice> timeoutNotices(QueueEntry entry) {
        List<ChatNotice> notices = new ArrayList<ChatNotice>();
        for (UUID player : entry.players) {
            notices.add(new ChatNotice(player,
                    "§eQueue for §f" + entry.displayGroup + "§e timed out — no server became available."));
        }
        return notices;
    }

    private void sendNotices(List<ChatNotice> notices) {
        if (bridge == null) {
            return;
        }
        for (ChatNotice notice : notices) {
            try {
                bridge.sendChat(notice.playerId, notice.text);
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
    }

    private boolean allAreOnEvery(List<ConnectionTactics.Candidate> servers, List<UUID> players) {
        for (ConnectionTactics.Candidate server : servers) {
            for (UUID player : players) {
                if (!isOn(player, server.name())) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean isOn(UUID player, String serverName) {
        return ConnectionTactics.sameServer(bridge.currentServer(player), serverName);
    }

    private int playersInGroupLocked(String normalizedGroup) {
        Deque<QueueEntry> deque = queuesByGroup.get(normalizedGroup);
        int players = 0;
        if (deque != null) {
            for (QueueEntry entry : deque) {
                players += entry.players.size();
            }
        }
        return players;
    }

    private int positionLocked(String normalizedGroup, UUID playerId) {
        Deque<QueueEntry> deque = queuesByGroup.get(normalizedGroup);
        if (deque == null) {
            return 0;
        }
        int pos = 1;
        for (QueueEntry entry : deque) {
            if (entry.players.contains(playerId)) {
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
}
