package com.aelion.aero.common.command;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.common.control.ConnectionTactics;
import com.aelion.aero.common.util.Strings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Pure planner for {@code /ae send <all|server:<name>|group:<name>> <target>}.
 *
 * <p>Resolves source players, skips players already on the target server/group, and spreads load
 * evenly across healthy target group members using {@link ConnectionTactics}.
 */
public final class MassTransferPlanner {

    private MassTransferPlanner() {
    }

    public static final class PlayerLocation {
        private final UUID playerId;
        private final String playerName;
        private final String currentServer;

        public PlayerLocation(UUID playerId, String playerName, String currentServer) {
            this.playerId = playerId;
            this.playerName = playerName == null ? "" : playerName;
            this.currentServer = currentServer == null ? "" : currentServer;
        }

        public UUID playerId() {
            return playerId;
        }

        public String playerName() {
            return playerName;
        }

        public String currentServer() {
            return currentServer;
        }
    }

    public static final class Assignment {
        private final UUID playerId;
        private final String playerName;
        private final String targetServer;

        public Assignment(UUID playerId, String playerName, String targetServer) {
            this.playerId = playerId;
            this.playerName = playerName;
            this.targetServer = targetServer;
        }

        public UUID playerId() {
            return playerId;
        }

        public String playerName() {
            return playerName;
        }

        public String targetServer() {
            return targetServer;
        }
    }

    public static final class Plan {
        private final boolean ok;
        private final String error;
        private final String targetLabel;
        private final List<Assignment> assignments;
        private final int skippedAlreadyOnTarget;
        private final int skippedNoCapacity;

        private Plan(
                boolean ok,
                String error,
                String targetLabel,
                List<Assignment> assignments,
                int skippedAlreadyOnTarget,
                int skippedNoCapacity
        ) {
            this.ok = ok;
            this.error = error;
            this.targetLabel = targetLabel;
            this.assignments = assignments == null
                    ? Collections.<Assignment>emptyList()
                    : Collections.unmodifiableList(assignments);
            this.skippedAlreadyOnTarget = skippedAlreadyOnTarget;
            this.skippedNoCapacity = skippedNoCapacity;
        }

        public static Plan error(String message) {
            return new Plan(false, message, null, Collections.<Assignment>emptyList(), 0, 0);
        }

        public static Plan ok(
                String targetLabel,
                List<Assignment> assignments,
                int skippedAlreadyOnTarget,
                int skippedNoCapacity
        ) {
            return new Plan(true, null, targetLabel, assignments, skippedAlreadyOnTarget, skippedNoCapacity);
        }

        public boolean isOk() {
            return ok;
        }

        public String error() {
            return error;
        }

        public String targetLabel() {
            return targetLabel;
        }

        public List<Assignment> assignments() {
            return assignments;
        }

        public int skippedAlreadyOnTarget() {
            return skippedAlreadyOnTarget;
        }

        public int skippedNoCapacity() {
            return skippedNoCapacity;
        }
    }

    /**
     * Plan a mass transfer using {@link ThreadLocalRandom}.
     */
    public static Plan plan(
            String sourceSpec,
            String targetSpec,
            List<PlayerLocation> onlinePlayers,
            List<ConnectionTactics.Candidate> candidates,
            List<FleetGroupSnapshot> fleetGroups,
            ConnectionTactics.RoundRobinState roundRobin
    ) {
        return plan(sourceSpec, targetSpec, onlinePlayers, candidates, fleetGroups, roundRobin,
                ThreadLocalRandom.current());
    }

    /**
     * Plan a mass transfer deterministically with a caller-supplied {@link Random}.
     */
    public static Plan plan(
            String sourceSpec,
            String targetSpec,
            List<PlayerLocation> onlinePlayers,
            List<ConnectionTactics.Candidate> candidates,
            List<FleetGroupSnapshot> fleetGroups,
            ConnectionTactics.RoundRobinState roundRobin,
            Random random
    ) {
        if (Strings.isBlank(sourceSpec) || Strings.isBlank(targetSpec)) {
            return Plan.error("Source selector and target are required.");
        }
        List<PlayerLocation> players = onlinePlayers == null
                ? Collections.<PlayerLocation>emptyList()
                : onlinePlayers;
        List<ConnectionTactics.Candidate> pool = candidates == null
                ? Collections.<ConnectionTactics.Candidate>emptyList()
                : candidates;
        List<FleetGroupSnapshot> groups = fleetGroups == null
                ? Collections.<FleetGroupSnapshot>emptyList()
                : fleetGroups;

        List<PlayerLocation> selected = selectSourcePlayers(sourceSpec.trim(), players, pool, groups);
        if (selected == null) {
            return Plan.error("Invalid source selector: " + sourceSpec
                    + " (expected all, server:<name>, or group:<name>).");
        }

        TargetResolution target = resolveTarget(targetSpec.trim(), pool, groups);
        if (!target.ok) {
            return Plan.error(target.error);
        }

        Set<String> targetMemberNames = new HashSet<String>();
        for (ConnectionTactics.Candidate member : target.members) {
            String sanitized = sanitize(member.name());
            if (!sanitized.isEmpty()) {
                targetMemberNames.add(sanitized);
            }
        }

        List<Assignment> assignments = new ArrayList<Assignment>();
        Map<String, Integer> virtualAdded = new HashMap<String, Integer>();
        int skippedAlready = 0;
        int skippedNoCap = 0;

        for (PlayerLocation player : selected) {
            if (player == null || player.playerId() == null) {
                continue;
            }
            String currentSanitized = sanitize(player.currentServer());
            if (!currentSanitized.isEmpty() && targetMemberNames.contains(currentSanitized)) {
                skippedAlready++;
                continue;
            }
            if (!target.isGroup) {
                ConnectionTactics.Candidate single = target.members.get(0);
                assignments.add(new Assignment(player.playerId(), player.playerName(), single.name()));
                continue;
            }

            List<ConnectionTactics.Candidate> joinableNow = buildEffectiveJoinable(target.members, virtualAdded);
            if (joinableNow.isEmpty()) {
                skippedNoCap++;
                continue;
            }
            ConnectionTactics.Candidate picked = ConnectionTactics.pickMember(
                    joinableNow,
                    target.strategy,
                    target.groupKey,
                    roundRobin,
                    random == null ? ThreadLocalRandom.current() : random
            );
            if (picked == null) {
                skippedNoCap++;
                continue;
            }
            String destName = picked.name();
            String destSanitized = sanitize(destName);
            Integer prev = virtualAdded.get(destSanitized);
            virtualAdded.put(destSanitized, Integer.valueOf((prev == null ? 0 : prev.intValue()) + 1));
            assignments.add(new Assignment(player.playerId(), player.playerName(), destName));
        }

        return Plan.ok(target.label, assignments, skippedAlready, skippedNoCap);
    }

    /**
     * Resolve all backend server names belonging to a group (matching by groupId or groupName).
     */
    public static Set<String> serverNamesInGroup(
            String groupKey,
            List<ConnectionTactics.Candidate> candidates,
            List<FleetGroupSnapshot> fleetGroups
    ) {
        if (Strings.isBlank(groupKey)) {
            return Collections.emptySet();
        }
        String needle = groupKey.trim();
        Set<String> groupIds = new HashSet<String>();
        groupIds.add(needle.toLowerCase(Locale.ROOT));
        Set<String> matchedServers = new LinkedHashSet<String>();

        if (fleetGroups != null) {
            for (FleetGroupSnapshot group : fleetGroups) {
                if (group == null) {
                    continue;
                }
                boolean matches = equalsIgnoreCase(group.id(), needle)
                        || equalsIgnoreCase(group.name(), needle);
                if (matches) {
                    if (Strings.isNotBlank(group.id())) {
                        groupIds.add(group.id().trim().toLowerCase(Locale.ROOT));
                    }
                    if (Strings.isNotBlank(group.name())) {
                        groupIds.add(group.name().trim().toLowerCase(Locale.ROOT));
                    }
                    for (FleetServerSnapshot m : group.members()) {
                        if (m != null) {
                            String proxy = Strings.isNotBlank(m.proxyName()) ? m.proxyName() : m.name();
                            String sanitized = sanitize(proxy);
                            if (!sanitized.isEmpty()) {
                                matchedServers.add(sanitized);
                            }
                        }
                    }
                }
            }
        }

        if (candidates != null) {
            for (ConnectionTactics.Candidate c : candidates) {
                if (c == null) {
                    continue;
                }
                String gid = c.groupId().toLowerCase(Locale.ROOT);
                String name = sanitize(c.name());
                if (!gid.isEmpty() && groupIds.contains(gid) && !name.isEmpty()) {
                    matchedServers.add(name);
                }
            }
        }
        return matchedServers;
    }

    private static List<PlayerLocation> selectSourcePlayers(
            String sourceSpec,
            List<PlayerLocation> players,
            List<ConnectionTactics.Candidate> candidates,
            List<FleetGroupSnapshot> fleetGroups
    ) {
        String lower = sourceSpec.toLowerCase(Locale.ROOT);
        if ("all".equals(lower)) {
            return new ArrayList<PlayerLocation>(players);
        }
        String serverNeedle = extractPrefixedValue(sourceSpec, "server");
        if (serverNeedle != null) {
            if (serverNeedle.isEmpty()) {
                return null;
            }
            String sanitizedServer = sanitize(serverNeedle);
            List<PlayerLocation> out = new ArrayList<PlayerLocation>();
            for (PlayerLocation p : players) {
                if (p != null && sanitize(p.currentServer()).equals(sanitizedServer)) {
                    out.add(p);
                }
            }
            return out;
        }
        String groupNeedle = extractPrefixedValue(sourceSpec, "group");
        if (groupNeedle != null) {
            if (groupNeedle.isEmpty()) {
                return null;
            }
            Set<String> groupServers = serverNamesInGroup(groupNeedle, candidates, fleetGroups);
            List<PlayerLocation> out = new ArrayList<PlayerLocation>();
            for (PlayerLocation p : players) {
                if (p != null && groupServers.contains(sanitize(p.currentServer()))) {
                    out.add(p);
                }
            }
            return out;
        }
        return null;
    }

    private static TargetResolution resolveTarget(
            String targetSpec,
            List<ConnectionTactics.Candidate> candidates,
            List<FleetGroupSnapshot> fleetGroups
    ) {
        String explicitServer = extractPrefixedValue(targetSpec, "server");
        if (explicitServer != null) {
            if (explicitServer.isEmpty()) {
                return TargetResolution.error("Target server name is empty.");
            }
            return resolveSingleServer(explicitServer, candidates);
        }
        String explicitGroup = extractPrefixedValue(targetSpec, "group");
        if (explicitGroup != null) {
            if (explicitGroup.isEmpty()) {
                return TargetResolution.error("Target group name is empty.");
            }
            return resolveGroup(explicitGroup, candidates, fleetGroups);
        }
        // Bare target: try exact server first, then group.
        ConnectionTactics.Candidate directServer = findCandidateByName(targetSpec, candidates);
        if (directServer != null) {
            return TargetResolution.singleServer(directServer);
        }
        TargetResolution groupMatch = resolveGroup(targetSpec, candidates, fleetGroups);
        if (groupMatch.ok) {
            return groupMatch;
        }
        return TargetResolution.error("Unknown target server or group: " + targetSpec);
    }

    private static TargetResolution resolveSingleServer(
            String serverName,
            List<ConnectionTactics.Candidate> candidates
    ) {
        ConnectionTactics.Candidate found = findCandidateByName(serverName, candidates);
        if (found == null) {
            return TargetResolution.error("Target server not registered: " + serverName);
        }
        return TargetResolution.singleServer(found);
    }

    private static TargetResolution resolveGroup(
            String groupKey,
            List<ConnectionTactics.Candidate> candidates,
            List<FleetGroupSnapshot> fleetGroups
    ) {
        Set<String> groupServerNames = serverNamesInGroup(groupKey, candidates, fleetGroups);
        if (groupServerNames.isEmpty()) {
            return TargetResolution.error("Unknown target group: " + groupKey);
        }
        List<ConnectionTactics.Candidate> members = new ArrayList<ConnectionTactics.Candidate>();
        String strategy = "balance";
        for (ConnectionTactics.Candidate c : candidates) {
            if (c != null && groupServerNames.contains(sanitize(c.name()))) {
                members.add(c);
                if (Strings.isNotBlank(c.playerDistribution())) {
                    strategy = c.playerDistribution();
                }
            }
        }
        if (members.isEmpty()) {
            return TargetResolution.error("Target group has no registered backends: " + groupKey);
        }
        List<ConnectionTactics.Candidate> joinable = buildEffectiveJoinable(
                members, Collections.<String, Integer>emptyMap());
        if (joinable.isEmpty()) {
            return TargetResolution.error("No healthy joinable server in target group: " + groupKey);
        }
        return TargetResolution.group("group:" + groupKey, groupKey, strategy, members);
    }

    private static List<ConnectionTactics.Candidate> buildEffectiveJoinable(
            List<ConnectionTactics.Candidate> members,
            Map<String, Integer> virtualAdded
    ) {
        List<ConnectionTactics.Candidate> out = new ArrayList<ConnectionTactics.Candidate>();
        for (ConnectionTactics.Candidate m : members) {
            if (m == null) {
                continue;
            }
            if (m.hasJoinable() && !m.joinable()) {
                continue;
            }
            String key = sanitize(m.name());
            Integer added = virtualAdded.get(key);
            int effectiveCurrent = m.currentPlayers() + (added == null ? 0 : added.intValue());
            // Respect maxPlayers capacity if the candidate tracks capacity (maxPlayers > 1 or explicit joinable).
            if (m.hasJoinable() && m.maxPlayers() > 0 && effectiveCurrent >= m.maxPlayers()) {
                continue;
            }
            out.add(new ConnectionTactics.Candidate(
                    m.name(),
                    m.groupId(),
                    m.playerDistribution(),
                    effectiveCurrent,
                    m.maxPlayers(),
                    true,
                    true,
                    m.role()
            ));
        }
        return out;
    }

    private static ConnectionTactics.Candidate findCandidateByName(
            String name,
            List<ConnectionTactics.Candidate> candidates
    ) {
        String sanitized = sanitize(name);
        if (sanitized.isEmpty()) {
            return null;
        }
        for (ConnectionTactics.Candidate c : candidates) {
            if (c != null && sanitize(c.name()).equals(sanitized)) {
                return c;
            }
        }
        return null;
    }

    public static String extractPrefixedValue(String raw, String prefix) {
        if (raw == null || prefix == null) {
            return null;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        String colonPrefix = prefix.toLowerCase(Locale.ROOT) + ":";
        if (lower.startsWith(colonPrefix)) {
            return raw.substring(colonPrefix.length()).trim();
        }
        String eqPrefix = prefix.toLowerCase(Locale.ROOT) + "=";
        if (lower.startsWith(eqPrefix)) {
            return raw.substring(eqPrefix.length()).trim();
        }
        return null;
    }

    private static boolean equalsIgnoreCase(String a, String b) {
        return a != null && b != null && a.trim().equalsIgnoreCase(b.trim());
    }

    private static String sanitize(String name) {
        if (name == null) {
            return "";
        }
        return name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "");
    }

    private static final class TargetResolution {
        final boolean ok;
        final String error;
        final boolean isGroup;
        final String label;
        final String groupKey;
        final String strategy;
        final List<ConnectionTactics.Candidate> members;

        private TargetResolution(
                boolean ok,
                String error,
                boolean isGroup,
                String label,
                String groupKey,
                String strategy,
                List<ConnectionTactics.Candidate> members
        ) {
            this.ok = ok;
            this.error = error;
            this.isGroup = isGroup;
            this.label = label;
            this.groupKey = groupKey;
            this.strategy = strategy;
            this.members = members;
        }

        static TargetResolution error(String message) {
            return new TargetResolution(false, message, false, null, null, null,
                    Collections.<ConnectionTactics.Candidate>emptyList());
        }

        static TargetResolution singleServer(ConnectionTactics.Candidate server) {
            return new TargetResolution(true, null, false, server.name(), null, null,
                    Collections.singletonList(server));
        }

        static TargetResolution group(
                String label,
                String groupKey,
                String strategy,
                List<ConnectionTactics.Candidate> members
        ) {
            return new TargetResolution(true, null, true, label, groupKey, strategy, members);
        }
    }
}
