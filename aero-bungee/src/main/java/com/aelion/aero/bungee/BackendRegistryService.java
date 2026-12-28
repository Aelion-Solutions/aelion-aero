package com.aelion.aero.bungee;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.api.ServerRole;
import com.aelion.aero.common.control.BackendEntry;
import com.aelion.aero.common.control.BackendRegistry;
import com.aelion.aero.common.control.ConnectionTactics;
import com.aelion.aero.common.control.ControlHttpUtil;
import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.util.Strings;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;

/**
 * Applies full-replace backend registries to the live Bungee server map safely.
 */
final class BackendRegistryService {

    static final int MAX_BACKENDS = 512;
    private static final int MAX_HOST_LENGTH = 253;

    private static final String NO_LOBBY = "No lobby available. Disconnected.";
    private static final String SERVER_OFFLINE = "Your server went offline. Sending you to a lobby…";

    private final ProxyServer proxy;
    private final Logger logger;
    private final SlotReservations reservations;
    private final AtomicReference<BackendRegistry> lastApplied =
            new AtomicReference<>(new BackendRegistry());
    private final ConnectionTactics.RoundRobinState roundRobin = new ConnectionTactics.RoundRobinState();
    private final Set<String> drainingBackends = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean proxyDraining = new AtomicBoolean(false);
    private final Object applyLock = new Object();
    private volatile Runnable onAppliedListener;

    BackendRegistryService(ProxyServer proxy, Logger logger) {
        this(proxy, logger, new SlotReservations());
    }

    BackendRegistryService(ProxyServer proxy, Logger logger, SlotReservations reservations) {
        this.reservations = reservations;
        this.proxy = proxy;
        this.logger = logger;
    }

    void setOnAppliedListener(Runnable listener) {
        this.onAppliedListener = listener;
    }

    private void notifyApplied() {
        Runnable listener = this.onAppliedListener;
        if (listener != null) {
            try {
                listener.run();
            } catch (RuntimeException e) {
                logger.warning("Post-apply listener failed: " + e.getMessage());
            }
        }
    }

    BackendRegistry snapshot() {
        return lastApplied.get();
    }

    boolean isProxyDraining() {
        return proxyDraining.get();
    }

    void setProxyDraining(boolean draining) {
        proxyDraining.set(draining);
    }

    boolean isBackendDraining(String name) {
        String s = sanitizeName(name);
        return !s.isEmpty() && drainingBackends.contains(s);
    }

    int drainingBackendsCount() {
        return drainingBackends.size();
    }

    void setBackendDraining(String name, boolean draining) {
        String s = sanitizeName(name);
        if (s.isEmpty()) {
            return;
        }
        if (draining) {
            drainingBackends.add(s);
        } else {
            boolean removed = drainingBackends.remove(s);
            if (removed) {
                notifyApplied();
            }
        }
    }

    /**
     * Return registered backends belonging to {@code groupKey} (matched by {@code groupId} or fleet
     * group {@code name}/{@code id}), with {@code virtualAdded} overlaid on live player counts.
     */
    private List<ConnectionTactics.Candidate> membersOfGroup(
            String groupKey,
            Map<String, Integer> virtualAdded,
            List<FleetGroupSnapshot> fleetGroups
    ) {
        if (Strings.isBlank(groupKey)) {
            return Collections.emptyList();
        }
        String needle = groupKey.trim();
        Set<String> matchedGroupIds = new HashSet<>();
        Map<String, FleetServerSnapshot> panelMembers = new HashMap<>();
        matchedGroupIds.add(needle.toLowerCase(Locale.ROOT));
        if (fleetGroups != null) {
            for (FleetGroupSnapshot g : fleetGroups) {
                if (g == null) {
                    continue;
                }
                if (needle.equalsIgnoreCase(g.id()) || needle.equalsIgnoreCase(g.name())) {
                    if (Strings.isNotBlank(g.id())) {
                        matchedGroupIds.add(g.id().trim().toLowerCase(Locale.ROOT));
                    }
                    if (Strings.isNotBlank(g.name())) {
                        matchedGroupIds.add(g.name().trim().toLowerCase(Locale.ROOT));
                    }
                    for (FleetServerSnapshot m : g.members()) {
                        if (m != null) {
                            String proxyName = Strings.isNotBlank(m.proxyName()) ? m.proxyName() : m.name();
                            String sanitized = sanitizeName(proxyName);
                            if (!sanitized.isEmpty()) {
                                panelMembers.put(sanitized, m);
                            }
                        }
                    }
                }
            }
        }
        List<ConnectionTactics.Candidate> members = new ArrayList<>();
        for (ConnectionTactics.Candidate c : buildRegisteredCandidates(virtualAdded)) {
            boolean groupMatches = (Strings.isNotBlank(c.groupId())
                    && matchedGroupIds.contains(c.groupId().trim().toLowerCase(Locale.ROOT)))
                    || panelMembers.containsKey(sanitizeName(c.name()));
            if (groupMatches) {
                members.add(withPanelState(c, panelMembers.get(sanitizeName(c.name()))));
            }
        }
        return members;
    }

    /**
     * The panel only pushes the registry when a server changes state, so a server that was full back
     * then stays marked as not joinable. The polled fleet snapshot knows when it has room again. A
     * server that was closed for any other reason stays closed until the next push.
     */
    private ConnectionTactics.Candidate withPanelState(
            ConnectionTactics.Candidate candidate,
            FleetServerSnapshot panel
    ) {
        if (panel == null || !panel.joinable() || (candidate.hasJoinable() && candidate.joinable())
                || !wasFullWhenPushed(candidate.name())) {
            return candidate;
        }
        int maxPlayers = panel.maxPlayers() > 0 ? panel.maxPlayers() : Integer.MAX_VALUE;
        return new ConnectionTactics.Candidate(
                candidate.name(),
                candidate.groupId(),
                candidate.playerDistribution(),
                candidate.currentPlayers(),
                maxPlayers,
                candidate.currentPlayers() < maxPlayers,
                true,
                candidate.role());
    }

    ServerRole roleOf(String serverName) {
        String wanted = sanitizeName(serverName);
        for (BackendEntry entry : lastApplied.get().validBackends()) {
            if (sanitizeName(entry.getName()).equals(wanted)) {
                return ServerRole.valueOf(entry.getRole().name());
            }
        }
        return ServerRole.UNKNOWN;
    }

    private boolean wasFullWhenPushed(String serverName) {
        for (BackendEntry entry : lastApplied.get().validBackends()) {
            if (sanitizeName(entry.getName()).equals(sanitizeName(serverName))) {
                return entry.getMaxPlayers() > 0 && entry.getCurrentPlayers() >= entry.getMaxPlayers();
            }
        }
        return false;
    }

    /**
     * Player limit of the biggest registered backend in {@code groupKey}, or {@code 0} if there is
     * none or one of them has no known limit.
     */
    int largestServerInGroup(String groupKey, List<FleetGroupSnapshot> fleetGroups) {
        Set<String> members = new HashSet<>();
        for (ConnectionTactics.Candidate c : membersOfGroup(groupKey, Collections.emptyMap(), fleetGroups)) {
            members.add(sanitizeName(c.name()));
        }
        int largest = 0;
        for (BackendEntry entry : lastApplied.get().validBackends()) {
            if (members.contains(sanitizeName(entry.getName()))) {
                if (entry.getMaxPlayers() <= 0) {
                    return 0;
                }
                largest = Math.max(largest, entry.getMaxPlayers());
            }
        }
        return largest;
    }

    /**
     * Registered backend by name with {@code virtualAdded} overlaid on its player count, or
     * {@code null}. Draining backends are not joinable.
     */
    ConnectionTactics.Candidate findCandidate(
            String serverName,
            Map<String, Integer> virtualAdded,
            List<FleetGroupSnapshot> fleetGroups
    ) {
        String wanted = sanitizeName(serverName);
        for (ConnectionTactics.Candidate c : registeredCandidates(virtualAdded)) {
            if (sanitizeName(c.name()).equals(wanted)) {
                return drainingBackends.contains(wanted) ? c : withPanelState(c, panelServer(wanted, fleetGroups));
            }
        }
        return null;
    }

    private static FleetServerSnapshot panelServer(String sanitizedName, List<FleetGroupSnapshot> fleetGroups) {
        for (FleetGroupSnapshot group : fleetGroups) {
            for (FleetServerSnapshot member : group.members()) {
                String proxyName = Strings.isNotBlank(member.proxyName()) ? member.proxyName() : member.name();
                if (sanitizeName(proxyName).equals(sanitizedName)) {
                    return member;
                }
            }
        }
        return null;
    }

    /**
     * Whether any registered backend belongs to {@code groupKey}, joinable or not.
     */
    boolean servesGroup(String groupKey, List<FleetGroupSnapshot> fleetGroups) {
        return !membersOfGroup(groupKey, Collections.emptyMap(), fleetGroups).isEmpty();
    }

    /**
     * Return registered, non-draining, truly joinable candidates belonging to {@code groupKey},
     * with {@code virtualAdded} overlaid on live player counts.
     */
    List<ConnectionTactics.Candidate> joinableCandidatesForGroup(
            String groupKey,
            Map<String, Integer> virtualAdded,
            List<FleetGroupSnapshot> fleetGroups
    ) {
        List<ConnectionTactics.Candidate> joinable = new ArrayList<>();
        for (ConnectionTactics.Candidate c : membersOfGroup(groupKey, virtualAdded, fleetGroups)) {
            if (drainingBackends.contains(sanitizeName(c.name()))) {
                continue;
            }
            boolean isJoinable = !c.hasJoinable() || c.joinable();
            boolean hasCapacity = c.maxPlayers() <= 0 || c.currentPlayers() < c.maxPlayers();
            if (isJoinable && hasCapacity) {
                joinable.add(c);
            }
        }
        return joinable;
    }

    /**
     * Strictly resolve a currently joinable, non-draining target in {@code groupKey}.
     * Returns empty if 0 joinable servers exist (allowing callers to enqueue via JoinQueueService).
     */
    Optional<ServerInfo> resolveJoinableGroupTarget(
            String groupKey,
            Set<String> excludeNames,
            Map<String, Integer> virtualAdded,
            List<FleetGroupSnapshot> fleetGroups
    ) {
        if (Strings.isBlank(groupKey)) {
            return Optional.empty();
        }
        Set<String> excluded = normalizeExcludes(excludeNames);
        List<ConnectionTactics.Candidate> candidates =
                joinableCandidatesForGroup(groupKey, virtualAdded, fleetGroups);
        List<ConnectionTactics.Candidate> filtered = new ArrayList<>();
        String strategy = "balance";
        for (ConnectionTactics.Candidate c : candidates) {
            String name = sanitizeName(c.name());
            if (name.isEmpty() || excluded.contains(name)) {
                continue;
            }
            filtered.add(c);
            if (Strings.isNotBlank(c.playerDistribution())) {
                strategy = c.playerDistribution();
            }
        }
        if (filtered.isEmpty()) {
            return Optional.empty();
        }
        ConnectionTactics.Candidate picked = ConnectionTactics.pickMember(
                filtered, strategy, groupKey.trim(), roundRobin, ThreadLocalRandom.current());
        if (picked == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(proxy.getServerInfo(sanitizeName(picked.name())));
    }

    Optional<ServerInfo> resolveGroupTarget(
            String groupKey,
            Set<String> excludeNames,
            Map<String, Integer> virtualAdded
    ) {
        if (Strings.isBlank(groupKey)) {
            return Optional.empty();
        }
        String needle = groupKey.trim();
        Set<String> excluded = normalizeExcludes(excludeNames);
        List<ConnectionTactics.Candidate> candidates = buildRegisteredCandidates(virtualAdded);
        List<ConnectionTactics.Candidate> matching = new ArrayList<>();
        String strategy = "balance";
        for (ConnectionTactics.Candidate c : candidates) {
            String name = sanitizeName(c.name());
            if (name.isEmpty() || excluded.contains(name) || drainingBackends.contains(name)) {
                continue;
            }
            if (needle.equalsIgnoreCase(c.groupId())) {
                matching.add(c);
                if (Strings.isNotBlank(c.playerDistribution())) {
                    strategy = c.playerDistribution();
                }
            }
        }
        if (matching.isEmpty()) {
            return Optional.empty();
        }
        ConnectionTactics.Candidate picked = ConnectionTactics.pickMember(
                matching, strategy, needle, roundRobin, ThreadLocalRandom.current());
        if (picked == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(proxy.getServerInfo(sanitizeName(picked.name())));
    }

    Optional<ServerInfo> resolveInitialServer(String excludeName) {
        Set<String> excluded = Strings.isBlank(excludeName)
                ? Collections.emptySet()
                : Collections.singleton(sanitizeName(excludeName));
        return resolveInitialServer(excluded, reservations.counts());
    }

    Optional<ServerInfo> resolveInitialServer(
            Set<String> excludeNames,
            Map<String, Integer> virtualAdded
    ) {
        Set<String> excluded = new HashSet<>(normalizeExcludes(excludeNames));
        excluded.addAll(drainingBackends);

        List<ConnectionTactics.Candidate> registered = buildRegisteredCandidates(virtualAdded);
        String picked = ConnectionTactics.pickInitialServerExcluding(registered, excluded, roundRobin);
        if (picked != null) {
            ServerInfo info = proxy.getServerInfo(sanitizeName(picked));
            if (info != null) {
                return Optional.of(info);
            }
        }
        return Optional.empty();
    }

    List<ConnectionTactics.Candidate> registeredCandidates() {
        return registeredCandidates(reservations.counts());
    }

    private List<ConnectionTactics.Candidate> registeredCandidates(Map<String, Integer> virtualAdded) {
        List<ConnectionTactics.Candidate> fromRegistry = buildRegisteredCandidates(virtualAdded);
        Set<String> seen = new HashSet<>();
        List<ConnectionTactics.Candidate> out = new ArrayList<>();
        for (ConnectionTactics.Candidate c : fromRegistry) {
            String sanitized = sanitizeName(c.name());
            if (sanitized.isEmpty()) {
                continue;
            }
            seen.add(sanitized);
            boolean draining = drainingBackends.contains(sanitized);
            out.add(new ConnectionTactics.Candidate(
                    c.name(),
                    c.groupId(),
                    c.playerDistribution(),
                    c.currentPlayers(),
                    c.maxPlayers(),
                    !draining && c.joinable(),
                    c.hasJoinable() || draining,
                    c.role()));
        }
        for (ServerInfo info : snapshotServers().values()) {
            String rawName = info.getName();
            String sanitized = sanitizeName(rawName);
            if (!sanitized.isEmpty() && seen.add(sanitized)) {
                boolean draining = drainingBackends.contains(sanitized);
                out.add(new ConnectionTactics.Candidate(
                        rawName,
                        "",
                        "balance",
                        info.getPlayers().size(),
                        Integer.MAX_VALUE,
                        !draining,
                        draining,
                        com.aelion.aero.common.control.ProxyBackendRole.BACKEND));
            }
        }
        return out;
    }

    private List<ConnectionTactics.Candidate> buildRegisteredCandidates(Map<String, Integer> virtualAdded) {
        BackendRegistry registry = lastApplied.get();
        Map<String, ServerInfo> serverSnapshot = snapshotServers();
        List<ConnectionTactics.Candidate> candidates = ConnectionTactics.candidatesFrom(
                registry.validBackends(),
                name -> {
                    String s = sanitizeName(name);
                    ServerInfo info = findInSnapshot(serverSnapshot, s);
                    if (info == null) {
                        return -1;
                    }
                    int live = info.getPlayers().size();
                    int extra = virtualAdded == null ? 0 : virtualAdded.getOrDefault(s, 0);
                    return live + extra;
                }
        );
        List<ConnectionTactics.Candidate> registered = new ArrayList<>();
        for (ConnectionTactics.Candidate c : candidates) {
            String name = sanitizeName(c.name());
            if (!name.isEmpty() && findInSnapshot(serverSnapshot, name) != null) {
                registered.add(c);
            }
        }
        return registered;
    }

    private Map<String, ServerInfo> snapshotServers() {
        return copyServers(proxy);
    }

    /** BungeeCord returns its live map, which this class changes under the same lock. */
    static Map<String, ServerInfo> copyServers(ProxyServer proxy) {
        Map<String, ServerInfo> servers = proxy.getServers();
        synchronized (servers) {
            return new HashMap<>(servers);
        }
    }

    private static ServerInfo findInSnapshot(Map<String, ServerInfo> snapshot, String sanitizedName) {
        ServerInfo direct = snapshot.get(sanitizedName);
        if (direct != null) {
            return direct;
        }
        for (ServerInfo info : snapshot.values()) {
            if (sanitizeName(info.getName()).equals(sanitizedName)) {
                return info;
            }
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    ApplyResult apply(BackendRegistry registry) {
        BackendRegistry desired = registry == null ? new BackendRegistry() : registry;
        // Pre-parse addresses BEFORE acquiring locks so DNS resolution never blocks under synchronized.
        Map<String, ParsedBackend> parsedByName = new LinkedHashMap<>();
        for (BackendEntry entry : desired.validBackends()) {
            if (parsedByName.size() >= MAX_BACKENDS) {
                logger.warning("Backend registry exceeds maximum of " + MAX_BACKENDS + " entries; truncating excess entries");
                break;
            }
            String name = sanitizeName(entry.getName());
            if (name.isEmpty()) {
                continue;
            }
            InetSocketAddress address = parseAddress(entry.getAddress());
            if (address == null) {
                logger.warning("Skipping backend " + name + " — invalid address "
                        + Strings.sanitizeForLog(entry.getAddress(), 128));
                continue;
            }
            parsedByName.put(name, new ParsedBackend(entry, address));
        }

        ApplyResult result;
        synchronized (applyLock) {
            int registered = 0;
            int updated = 0;
            int removed = 0;
            List<BackendEntry> appliedEntries = new ArrayList<>(parsedByName.size());
            Map<String, ServerInfo> servers = proxy.getServers();
            List<Map.Entry<List<ProxiedPlayer>, ServerInfo>> pendingReconnects = new ArrayList<>();

            synchronized (servers) {
                for (Map.Entry<String, ParsedBackend> desiredEntry : parsedByName.entrySet()) {
                    String name = desiredEntry.getKey();
                    BackendEntry entry = desiredEntry.getValue().entry;
                    InetSocketAddress address = desiredEntry.getValue().address;
                    appliedEntries.add(entry);

                    if (entry.isDraining()) {
                        drainingBackends.add(name);
                    } else {
                        drainingBackends.remove(name);
                    }

                    ServerInfo existing = servers.get(name);
                    ServerInfo neu = proxy.constructServerInfo(name, address, "&1" + name, false);
                    if (existing != null) {
                        if (existing.getSocketAddress().equals(address)) {
                            continue;
                        }
                        List<ProxiedPlayer> movers = new ArrayList<>(existing.getPlayers());
                        servers.remove(name);
                        servers.put(name, neu);
                        if (!movers.isEmpty()) {
                            pendingReconnects.add(Map.entry(movers, neu));
                        }
                        updated++;
                    } else {
                        servers.put(name, neu);
                        registered++;
                    }
                }
            }

            for (Map.Entry<List<ProxiedPlayer>, ServerInfo> move : pendingReconnects) {
                for (ProxiedPlayer player : move.getKey()) {
                    player.sendMessage(BungeeBroadcastDispatcher.fromLegacyVisualOnly(SERVER_OFFLINE));
                    player.connect(move.getValue());
                }
            }

            // Only store successfully parsed/applied entries in lastApplied.
            lastApplied.set(new BackendRegistry(appliedEntries));

            List<Map.Entry<String, ServerInfo>> toRemove = new ArrayList<>();
            Set<String> removingNames = new HashSet<>();
            synchronized (servers) {
                for (String name : new HashSet<>(servers.keySet())) {
                    String sanitized = sanitizeName(name);
                    if (!parsedByName.containsKey(sanitized)) {
                        ServerInfo leaving = servers.get(name);
                        if (leaving != null) {
                            toRemove.add(Map.entry(name, leaving));
                        }
                        removingNames.add(sanitized);
                    }
                }
            }

            // Exclude ALL toRemove servers before choosing evacuation targets, spreading load per player.
            Map<String, Integer> virtualAdded = new HashMap<>(reservations.counts());
            for (Map.Entry<String, ServerInfo> item : toRemove) {
                String rawName = item.getKey();
                String sanitized = sanitizeName(rawName);
                evacuatePlayers(item.getValue(), sanitized, removingNames, virtualAdded, null, null, NO_LOBBY);
                synchronized (servers) {
                    servers.remove(rawName);
                }
                drainingBackends.remove(sanitized);
                removed++;
            }

            logger.info("Applied backend registry: +" + registered + " ~" + updated + " -" + removed
                    + " (total " + appliedEntries.size() + ")");
            result = new ApplyResult(registered, updated, removed, appliedEntries.size());
        }
        notifyApplied();
        return result;
    }

    int evacuateServerForDrain(
            String serverName,
            String targetServer,
            String targetGroup,
            String kickReason
    ) {
        return evacuateServerForDrain(serverName, Collections.emptySet(), targetServer, targetGroup, kickReason);
    }

    int evacuateServerForDrain(
            String serverName,
            Set<String> extraExcludes,
            String targetServer,
            String targetGroup,
            String kickReason
    ) {
        String sanitized = sanitizeName(serverName);
        ServerInfo leaving = proxy.getServerInfo(sanitized);
        if (leaving == null) {
            return 0;
        }
        String disconnect = Strings.isBlank(kickReason) ? NO_LOBBY : kickReason;
        Set<String> excluded = new HashSet<>(normalizeExcludes(extraExcludes));
        excluded.add(sanitized);
        Map<String, Integer> virtualAdded = new HashMap<>(reservations.counts());
        return evacuatePlayers(
                leaving,
                sanitized,
                excluded,
                virtualAdded,
                targetServer,
                targetGroup,
                disconnect);
    }

    private int evacuatePlayers(
            ServerInfo leaving,
            String leavingName,
            Set<String> excludedNames,
            Map<String, Integer> virtualAdded,
            String explicitTargetServer,
            String explicitTargetGroup,
            String disconnectMsg
    ) {
        Set<ProxiedPlayer> players = new HashSet<>(leaving.getPlayers());
        if (players.isEmpty()) {
            return 0;
        }
        int moved = 0;
        int disconnected = 0;
        for (ProxiedPlayer player : players) {
            Optional<ServerInfo> target = pickEvacuationTarget(
                    excludedNames, virtualAdded, explicitTargetServer, explicitTargetGroup);
            if (target.isPresent()) {
                ServerInfo dest = target.get();
                String destName = sanitizeName(dest.getName());
                virtualAdded.merge(destName, 1, Integer::sum);
                moved++;
                player.sendMessage(BungeeBroadcastDispatcher.fromLegacyVisualOnly(SERVER_OFFLINE));
                reservations.reserve(player.getUniqueId(), destName);
                player.connect(dest, (ok, error) -> {
                    if (error != null || !Boolean.TRUE.equals(ok)) {
                        reservations.failed(player.getUniqueId(), destName);
                    }
                });
            } else {
                disconnected++;
                player.disconnect(BungeeBroadcastDispatcher.fromLegacyVisualOnly(disconnectMsg));
            }
        }
        logger.info("Evacuated " + players.size() + " player(s) from " + leavingName
                + " (transferred=" + moved + ", disconnected=" + disconnected + ")");
        return moved;
    }

    private Optional<ServerInfo> pickEvacuationTarget(
            Set<String> excludedNames,
            Map<String, Integer> virtualAdded,
            String explicitTargetServer,
            String explicitTargetGroup
    ) {
        if (Strings.isNotBlank(explicitTargetServer)) {
            String targetName = sanitizeName(explicitTargetServer);
            if (!excludedNames.contains(targetName)) {
                ServerInfo server = proxy.getServerInfo(targetName);
                if (server != null) {
                    return Optional.of(server);
                }
            }
        }
        if (Strings.isNotBlank(explicitTargetGroup)) {
            Optional<ServerInfo> groupTarget =
                    resolveGroupTarget(explicitTargetGroup, excludedNames, virtualAdded);
            if (groupTarget.isPresent()) {
                return groupTarget;
            }
        }
        return resolveInitialServer(excludedNames, virtualAdded);
    }

    private static Set<String> normalizeExcludes(Set<String> names) {
        if (names == null || names.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new HashSet<>(names.size());
        for (String name : names) {
            String s = sanitizeName(name);
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    static String sanitizeName(String name) {
        if (name == null) {
            return "";
        }
        return name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "");
    }

    static InetSocketAddress parseAddress(String address) {
        return ControlHttpUtil.parseBackendAddress(address);
    }

    private record ParsedBackend(BackendEntry entry, InetSocketAddress address) {
    }

    record ApplyResult(int registered, int updated, int removed, int total) {
    }
}
