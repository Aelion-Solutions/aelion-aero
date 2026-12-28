package com.aelion.aero.common.control;

import com.aelion.aero.common.util.Strings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * Pure connection-tactic selection for proxy initial join (and related picks).
 * Mirrors panel pickJoinableMember: fill_first, balance, random, round_robin
 * (lowest_ping maps to balance).
 */
public final class ConnectionTactics {

    private ConnectionTactics() {
    }

    /**
     * One join candidate with group CT metadata and live-ish player counts.
     */
    public static final class Candidate {
        private final String name;
        private final String groupId;
        private final String playerDistribution;
        private final int currentPlayers;
        private final int maxPlayers;
        private final boolean joinable;
        private final boolean hasJoinable;
        private final ProxyBackendRole role;

        public Candidate(
                String name,
                String groupId,
                String playerDistribution,
                int currentPlayers,
                int maxPlayers,
                boolean joinable,
                boolean hasJoinable,
                ProxyBackendRole role
        ) {
            this.name = name == null ? "" : name;
            this.groupId = groupId == null ? "" : groupId.trim();
            this.playerDistribution = playerDistribution == null ? "" : playerDistribution.trim();
            this.role = role == null ? ProxyBackendRole.BACKEND : role;
            this.maxPlayers = maxPlayers < 1 ? 1 : maxPlayers;
            this.currentPlayers = currentPlayers < 0 ? 0 : currentPlayers;
            this.joinable = joinable;
            this.hasJoinable = hasJoinable;
        }

        public String name() {
            return name;
        }

        public String groupId() {
            return groupId;
        }

        public String playerDistribution() {
            return playerDistribution;
        }

        public int currentPlayers() {
            return currentPlayers;
        }

        public int maxPlayers() {
            return maxPlayers;
        }

        public boolean joinable() {
            return joinable;
        }

        public boolean hasJoinable() {
            return hasJoinable;
        }

        public ProxyBackendRole role() {
            return role;
        }

        boolean isOpen() {
            return !hasJoinable || joinable;
        }
    }

    /**
     * Bounded LRU in-memory round-robin counters keyed by group id (or strategy scope).
     */
    public static final class RoundRobinState {
        public static final int DEFAULT_MAX_SCOPES = 1024;

        private final int maxScopes;
        private final Map<String, AtomicInteger> counters;

        public RoundRobinState() {
            this(DEFAULT_MAX_SCOPES);
        }

        public RoundRobinState(int maxScopes) {
            this.maxScopes = Math.max(1, maxScopes);
            this.counters = new LinkedHashMap<String, AtomicInteger>(16, 0.75f, true) {
                private static final long serialVersionUID = 1L;

                @Override
                protected boolean removeEldestEntry(Map.Entry<String, AtomicInteger> eldest) {
                    return size() > RoundRobinState.this.maxScopes;
                }
            };
        }

        public synchronized int nextIndex(String key, int size) {
            if (size <= 0) {
                return 0;
            }
            String scope = Strings.isBlank(key) ? "_" : key;
            AtomicInteger counter = counters.get(scope);
            if (counter == null) {
                counter = new AtomicInteger();
                counters.put(scope, counter);
            }
            int value = counter.getAndIncrement();
            int mod = value % size;
            return mod < 0 ? mod + size : mod;
        }

        synchronized int size() {
            return counters.size();
        }
    }

    /**
     * Pick the best lobby/try server name using group CT when metadata is present.
     *
     * @param candidates registry backends that are currently registered on the proxy
     * @param excludeName sanitized name to skip (evacuating server), or blank
     * @param rr round-robin state (may be null → balance fallback for RR)
     * @return chosen backend name, or null if none
     */
    public static String pickInitialServer(
            List<Candidate> candidates,
            String excludeName,
            RoundRobinState rr
    ) {
        return pickInitialServer(candidates, excludeName, rr, ThreadLocalRandom.current());
    }

    /**
     * Pick the best lobby/try server name excluding all names in {@code excludeNames}.
     */
    public static String pickInitialServerExcluding(
            List<Candidate> candidates,
            Set<String> excludeNames,
            RoundRobinState rr
    ) {
        return pickInitialServerExcluding(candidates, excludeNames, rr, ThreadLocalRandom.current());
    }

    static String pickInitialServer(
            List<Candidate> candidates,
            String excludeName,
            RoundRobinState rr,
            Random random
    ) {
        Set<String> excluded = Collections.emptySet();
        String sanitized = sanitize(excludeName);
        if (!sanitized.isEmpty()) {
            excluded = Collections.singleton(sanitized);
        }
        return pickInitialServerExcluding(candidates, excluded, rr, random);
    }

    static String pickInitialServerExcluding(
            List<Candidate> candidates,
            Set<String> excludeNames,
            RoundRobinState rr,
            Random random
    ) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        Set<String> excluded = normalizeExcludes(excludeNames);

        List<Candidate> lobbies = filterRole(candidates, ProxyBackendRole.LOBBY, excluded);
        List<Candidate> tryRole = filterRole(candidates, ProxyBackendRole.TRY, excluded);

        // Pass 1: truly joinable grouped lobbies (spilling across all lobby groups before overflow).
        String picked = pickAmongGrouped(lobbies, rr, random, true);
        if (picked != null) {
            return picked;
        }

        // Pass 2: truly joinable ungrouped lobbies.
        picked = pickFirstJoinableUngrouped(lobbies);
        if (picked != null) {
            return picked;
        }

        // Pass 3: truly joinable grouped TRY servers (spilling across all TRY groups).
        picked = pickAmongGrouped(tryRole, rr, random, true);
        if (picked != null) {
            return picked;
        }

        // Pass 4: truly joinable ungrouped TRY servers.
        picked = pickFirstJoinableUngrouped(tryRole);
        if (picked != null) {
            return picked;
        }

        // Pass 5 (overflow fallback): allow unjoinable grouped/ungrouped LOBBY or TRY servers only.
        // Never leak initial or fallback joins into arbitrary non-lobby BACKEND servers.
        picked = pickAmongGrouped(lobbies, rr, random, false);
        if (picked != null) {
            return picked;
        }
        if (!lobbies.isEmpty()) {
            return lobbies.get(0).name();
        }
        picked = pickAmongGrouped(tryRole, rr, random, false);
        if (picked != null) {
            return picked;
        }
        if (!tryRole.isEmpty()) {
            return tryRole.get(0).name();
        }
        return null;
    }

    private static String pickFirstJoinableUngrouped(List<Candidate> roleCandidates) {
        for (Candidate c : roleCandidates) {
            if (Strings.isBlank(c.groupId()) && c.isOpen()) {
                return c.name();
            }
        }
        return null;
    }

    private static String pickAmongGrouped(
            List<Candidate> roleCandidates,
            RoundRobinState rr,
            Random random,
            boolean joinableOnly
    ) {
        if (roleCandidates.isEmpty()) {
            return null;
        }
        Map<String, List<Candidate>> byGroup = new HashMap<String, List<Candidate>>();
        for (Candidate c : roleCandidates) {
            if (Strings.isBlank(c.groupId())) {
                continue;
            }
            List<Candidate> bucket = byGroup.get(c.groupId());
            if (bucket == null) {
                bucket = new ArrayList<Candidate>();
                byGroup.put(c.groupId(), bucket);
            }
            bucket.add(c);
        }
        if (byGroup.isEmpty()) {
            return null;
        }
        List<String> groupIds = new ArrayList<String>(byGroup.keySet());
        Collections.sort(groupIds);
        for (String groupId : groupIds) {
            List<Candidate> members = byGroup.get(groupId);
            if (members == null || members.isEmpty()) {
                continue;
            }
            String strategy = "balance";
            for (Candidate m : members) {
                if (Strings.isNotBlank(m.playerDistribution())) {
                    strategy = m.playerDistribution();
                    break;
                }
            }
            Candidate chosen = pickMemberInternal(members, strategy, groupId, rr, random, joinableOnly);
            if (chosen != null) {
                return chosen.name();
            }
        }
        return null;
    }

    /**
     * Select one member with the given strategy (same rules as panel pickJoinableMember).
     */
    public static Candidate pickMember(
            List<Candidate> members,
            String strategy,
            String groupId,
            RoundRobinState rr,
            Random random
    ) {
        return pickMemberInternal(members, strategy, groupId, rr, random, false);
    }

    private static Candidate pickMemberInternal(
            List<Candidate> members,
            String strategy,
            String groupId,
            RoundRobinState rr,
            Random random,
            boolean joinableOnly
    ) {
        if (members == null || members.isEmpty()) {
            return null;
        }
        List<Candidate> joinable = new ArrayList<Candidate>();
        for (Candidate m : members) {
            if (m == null) {
                continue;
            }
            if (m.isOpen()) {
                joinable.add(m);
            }
        }
        if (joinable.isEmpty()) {
            if (joinableOnly) {
                return null;
            }
            joinable = new ArrayList<Candidate>(members);
        }
        String tactic = strategy == null ? "" : strategy.trim().toLowerCase(Locale.ROOT);
        if ("fill_first".equals(tactic)) {
            Collections.sort(joinable, new Comparator<Candidate>() {
                @Override
                public int compare(Candidate a, Candidate b) {
                    int byPlayers = Integer.compare(b.currentPlayers(), a.currentPlayers());
                    if (byPlayers != 0) {
                        return byPlayers;
                    }
                    return String.CASE_INSENSITIVE_ORDER.compare(a.name(), b.name());
                }
            });
            return joinable.get(0);
        }
        if ("random".equals(tactic)) {
            return joinable.get(random.nextInt(joinable.size()));
        }
        if ("round_robin".equals(tactic) && rr != null) {
            List<Candidate> ordered = new ArrayList<Candidate>(joinable);
            Collections.sort(ordered, new Comparator<Candidate>() {
                @Override
                public int compare(Candidate a, Candidate b) {
                    return sanitize(a.name()).compareTo(sanitize(b.name()));
                }
            });
            return ordered.get(rr.nextIndex(groupId, ordered.size()));
        }
        Collections.sort(joinable, new Comparator<Candidate>() {
            @Override
            public int compare(Candidate a, Candidate b) {
                int byPlayers = Integer.compare(a.currentPlayers(), b.currentPlayers());
                if (byPlayers != 0) {
                    return byPlayers;
                }
                return String.CASE_INSENSITIVE_ORDER.compare(a.name(), b.name());
            }
        });
        return joinable.get(0);
    }

    /**
     * Keep the candidates that can take all of {@code players}. Players already on a candidate need
     * no extra slot there, but a server that holds all of them already is no target.
     */
    public static List<Candidate> withRoomFor(
            Collection<UUID> players,
            List<Candidate> candidates,
            Function<UUID, String> currentServer
    ) {
        List<Candidate> out = new ArrayList<Candidate>();
        for (Candidate c : candidates) {
            int moving = 0;
            for (UUID player : players) {
                if (!sameServer(currentServer.apply(player), c.name())) {
                    moving++;
                }
            }
            if (moving > 0 && c.maxPlayers() - c.currentPlayers() >= moving) {
                out.add(c);
            }
        }
        return out;
    }

    static boolean sameServer(String a, String b) {
        String left = sanitize(a);
        return !left.isEmpty() && left.equals(sanitize(b));
    }

    /**
     * Build candidates from registry entries, overlaying live player counts when provided.
     * Enforces live {@code current < max} even when {@code joinable: true} is present, and
     * marks {@code draining: true} entries as unjoinable.
     */
    public static List<Candidate> candidatesFrom(
            List<BackendEntry> entries,
            ToIntFunction<String> livePlayerCount
    ) {
        List<Candidate> out = new ArrayList<Candidate>();
        if (entries == null) {
            return out;
        }
        for (BackendEntry entry : entries) {
            if (entry == null || !entry.isValid()) {
                continue;
            }
            String name = entry.getName();
            int live = livePlayerCount == null ? -1 : livePlayerCount.applyAsInt(name);
            int current = live >= 0 ? live : entry.getCurrentPlayers();
            boolean hasCapacityLimit = entry.getMaxPlayers() > 0;
            int max = hasCapacityLimit ? entry.getMaxPlayers() : 1;
            boolean hasJoinable = entry.hasJoinable();
            boolean capacityOk = !hasCapacityLimit || current < max;
            boolean explicitJoinable = !hasJoinable || entry.isJoinable();
            boolean joinable = !entry.isDraining() && explicitJoinable && capacityOk;
            out.add(new Candidate(
                    name,
                    entry.getGroupId(),
                    entry.getPlayerDistribution(),
                    current,
                    max,
                    joinable,
                    hasJoinable || entry.isDraining() || live >= 0 || hasCapacityLimit,
                    entry.getRole()
            ));
        }
        return out;
    }

    private static Set<String> normalizeExcludes(Set<String> excludeNames) {
        if (excludeNames == null || excludeNames.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new HashSet<String>(excludeNames.size());
        for (String name : excludeNames) {
            String s = sanitize(name);
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    private static List<Candidate> filterRole(List<Candidate> all, ProxyBackendRole role, Set<String> excluded) {
        List<Candidate> out = new ArrayList<Candidate>();
        for (Candidate c : all) {
            if (c == null || c.role() != role) {
                continue;
            }
            String name = sanitize(c.name());
            if (name.isEmpty() || excluded.contains(name)) {
                continue;
            }
            out.add(c);
        }
        return out;
    }

    private static String sanitize(String name) {
        if (name == null) {
            return "";
        }
        return name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "");
    }
}
