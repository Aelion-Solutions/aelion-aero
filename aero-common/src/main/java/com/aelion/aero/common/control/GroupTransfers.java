package com.aelion.aero.common.control;

import com.aelion.aero.api.GroupTransferResult;
import com.aelion.aero.api.GroupTransferResult.PlayerOutcome;
import com.aelion.aero.api.GroupTransferResult.Status;
import com.aelion.aero.common.util.Strings;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Moves several players to the same backend: picks one with room for all of them, holds the slots,
 * then connects everyone.
 */
public final class GroupTransfers {

    /** Platform bridge for Velocity / Bungee (and tests). */
    public interface Bridge extends JoinQueueService.Bridge {

        /**
         * Backend by proxy name with {@code heldSlots} added to its player count, or {@code null} if
         * the proxy does not know it. Draining backends are returned as not joinable.
         */
        ConnectionTactics.Candidate findServer(String serverName, Map<String, Integer> heldSlots);

        /**
         * Connect the player. The future completes with {@code true} once they are on the server.
         */
        CompletableFuture<Boolean> connect(UUID playerId, String serverName);
    }

    private final Bridge bridge;
    private final SlotReservations reservations;
    private final JoinQueueService queue;
    /**
     * Running moves by target and players, so a double click joins the first move instead of
     * starting another.
     */
    private final Map<List<Object>, CompletableFuture<GroupTransferResult>> running =
            new ConcurrentHashMap<List<Object>, CompletableFuture<GroupTransferResult>>();
    private final ConnectionTactics.RoundRobinState roundRobin = new ConnectionTactics.RoundRobinState();

    public GroupTransfers(Bridge bridge, SlotReservations reservations, JoinQueueService queue) {
        this.bridge = bridge;
        this.reservations = reservations;
        this.queue = queue;
    }

    /** See {@code AeroFleetService.transferTogether}. */
    public CompletableFuture<GroupTransferResult> transferTogether(Collection<UUID> players, String groupKey) {
        Map<UUID, PlayerOutcome> outcomes = outcomesOf(players);
        List<UUID> online = onlineOf(outcomes);
        return once("group", groupKey, online, () -> moveToGroup(online, groupKey, outcomes));
    }

    private CompletableFuture<GroupTransferResult> moveToGroup(
            List<UUID> online,
            String groupKey,
            Map<UUID, PlayerOutcome> outcomes
    ) {
        String group = queue.resolveCanonicalGroup(groupKey);
        if (online.isEmpty() || group == null) {
            return done(Status.NO_CAPACITY, outcomes);
        }
        int largest = bridge.largestServerInGroup(group);
        if (largest > 0 && online.size() > largest) {
            return done(Status.TOO_LARGE, outcomes);
        }
        if (!queue.holdsSlotsForParty(group)) {
            String server = reservations.reserve(online, held -> pickInGroup(online, group, held));
            if (server != null) {
                return connectAll(online, server, outcomes);
            }
        }
        if (!queue.enqueueTogether(online, group).isAccepted()) {
            return done(Status.NO_CAPACITY, outcomes);
        }
        for (UUID player : online) {
            outcomes.put(player, PlayerOutcome.QUEUED);
        }
        return done(Status.QUEUED, outcomes);
    }

    /** See {@code AeroFleetService.connectTogether}. */
    public CompletableFuture<GroupTransferResult> connectTogether(Collection<UUID> players, String serverName) {
        Map<UUID, PlayerOutcome> outcomes = outcomesOf(players);
        List<UUID> online = onlineOf(outcomes);
        return once("server", serverName, online, () -> moveToServer(online, serverName, outcomes));
    }

    private CompletableFuture<GroupTransferResult> moveToServer(
            List<UUID> online,
            String serverName,
            Map<UUID, PlayerOutcome> outcomes
    ) {
        ConnectionTactics.Candidate target = Strings.isBlank(serverName)
                ? null
                : bridge.findServer(serverName, Collections.<String, Integer>emptyMap());
        if (online.isEmpty() || target == null) {
            return done(Status.NO_CAPACITY, outcomes);
        }
        if (online.size() > target.maxPlayers()) {
            return done(Status.TOO_LARGE, outcomes);
        }
        boolean allThere = true;
        for (UUID player : online) {
            allThere &= isOn(player, target.name());
        }
        String server = allThere ? target.name() : reservations.reserve(online, held -> {
            ConnectionTactics.Candidate now = bridge.findServer(serverName, held);
            boolean fits = now != null && now.isOpen() && !ConnectionTactics.withRoomFor(
                    online, Collections.singletonList(now), bridge::currentServer).isEmpty();
            return fits ? now.name() : null;
        });
        return server == null ? done(Status.NO_CAPACITY, outcomes) : connectAll(online, server, outcomes);
    }

    private CompletableFuture<GroupTransferResult> once(
            String kind,
            String target,
            List<UUID> online,
            Supplier<CompletableFuture<GroupTransferResult>> move
    ) {
        List<Object> key = Arrays.<Object>asList(
                kind, target == null ? "" : target.trim().toLowerCase(Locale.ROOT), new HashSet<UUID>(online));
        CompletableFuture<GroupTransferResult> result = new CompletableFuture<GroupTransferResult>();
        CompletableFuture<GroupTransferResult> current = running.putIfAbsent(key, result);
        if (current != null) {
            return current;
        }
        try {
            move.get().whenComplete((done, error) -> {
                running.remove(key, result);
                result.complete(done);
            });
        } catch (RuntimeException e) {
            running.remove(key, result);
            throw e;
        }
        return result;
    }

    private String pickInGroup(List<UUID> players, String group, Map<String, Integer> heldSlots) {
        List<ConnectionTactics.Candidate> fitting = ConnectionTactics.withRoomFor(
                players, bridge.joinableCandidatesForGroup(group, heldSlots), bridge::currentServer);
        String strategy = "balance";
        for (ConnectionTactics.Candidate c : fitting) {
            if (Strings.isNotBlank(c.playerDistribution())) {
                strategy = c.playerDistribution();
            }
        }
        ConnectionTactics.Candidate picked = ConnectionTactics.pickMember(
                fitting, strategy, group, roundRobin, ThreadLocalRandom.current());
        return picked == null ? null : picked.name();
    }

    private CompletableFuture<GroupTransferResult> connectAll(
            List<UUID> players,
            String server,
            Map<UUID, PlayerOutcome> outcomes
    ) {
        Map<UUID, PlayerOutcome> connected = new ConcurrentHashMap<UUID, PlayerOutcome>();
        List<CompletableFuture<?>> pending = new ArrayList<CompletableFuture<?>>();
        for (UUID player : players) {
            if (isOn(player, server)) {
                reservations.arrived(player, server);
                connected.put(player, PlayerOutcome.CONNECTED);
                continue;
            }
            pending.add(connect(player, server).handle((ok, error) -> {
                boolean arrived = error == null && Boolean.TRUE.equals(ok);
                if (!arrived) {
                    reservations.failed(player, server);
                }
                return connected.put(player, arrived ? PlayerOutcome.CONNECTED : PlayerOutcome.FAILED);
            }));
        }
        return CompletableFuture.allOf(pending.toArray(new CompletableFuture<?>[0])).thenApply(ignored -> {
            outcomes.putAll(connected);
            boolean everyone = Collections.frequency(outcomes.values(), PlayerOutcome.CONNECTED) == outcomes.size();
            return new GroupTransferResult(everyone ? Status.CONNECTED : Status.PARTIAL, server, outcomes);
        });
    }

    private CompletableFuture<Boolean> connect(UUID player, String server) {
        try {
            return bridge.connect(player, server);
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(false);
        }
    }

    private boolean isOn(UUID player, String server) {
        return ConnectionTactics.sameServer(bridge.currentServer(player), server);
    }

    private Map<UUID, PlayerOutcome> outcomesOf(Collection<UUID> players) {
        Map<UUID, PlayerOutcome> outcomes = new LinkedHashMap<UUID, PlayerOutcome>();
        if (players != null) {
            for (UUID player : players) {
                if (player != null) {
                    outcomes.put(player,
                            bridge.isPlayerOnline(player) ? PlayerOutcome.NOT_MOVED : PlayerOutcome.OFFLINE);
                }
            }
        }
        return outcomes;
    }

    private static List<UUID> onlineOf(Map<UUID, PlayerOutcome> outcomes) {
        List<UUID> online = new ArrayList<UUID>();
        for (Map.Entry<UUID, PlayerOutcome> entry : outcomes.entrySet()) {
            if (entry.getValue() != PlayerOutcome.OFFLINE) {
                online.add(entry.getKey());
            }
        }
        return online;
    }

    private static CompletableFuture<GroupTransferResult> done(Status status, Map<UUID, PlayerOutcome> outcomes) {
        return CompletableFuture.completedFuture(new GroupTransferResult(status, null, outcomes));
    }
}
