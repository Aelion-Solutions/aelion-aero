package com.aelion.aero.common.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.common.control.ConnectionTactics;
import com.aelion.aero.common.control.ProxyBackendRole;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MassTransferPlannerTest {

    @Test
    void sendAllToGroupSpreadsLoadEvenlyAndSkipsPlayersAlreadyInTargetGroup() {
        List<MassTransferPlanner.PlayerLocation> players = Arrays.asList(
                player("p1", "sky-1"),
                player("p2", "sky-1"),
                player("p3", "sky-2"),
                player("p4", "sky-2"),
                player("p5", "lobby-1"), // already in lobby group
                player("p6", "lobby-2")  // already in lobby group
        );

        // lobby-1 has 2 players, lobby-2 has 0 players -> first 2 should go to lobby-2, then 1 each!
        List<ConnectionTactics.Candidate> candidates = Arrays.asList(
                candidate("lobby-1", "grp_lobby", "balance", 2, 20, true, ProxyBackendRole.LOBBY),
                candidate("lobby-2", "grp_lobby", "balance", 0, 20, true, ProxyBackendRole.LOBBY),
                candidate("lobby-3", "grp_lobby", "balance", 0, 20, false, ProxyBackendRole.LOBBY), // draining/unjoinable
                candidate("sky-1", "grp_sky", "balance", 2, 16, true, ProxyBackendRole.BACKEND),
                candidate("sky-2", "grp_sky", "balance", 2, 16, true, ProxyBackendRole.BACKEND)
        );
        List<FleetGroupSnapshot> groups = Collections.singletonList(
                new FleetGroupSnapshot("grp_lobby", "Lobby", "running", 2, 60, 3, "online", Collections.emptyList())
        );

        MassTransferPlanner.Plan plan = MassTransferPlanner.plan(
                "all",
                "group:Lobby",
                players,
                candidates,
                groups,
                new ConnectionTactics.RoundRobinState(),
                new Random(42));

        assertTrue(plan.isOk());
        assertEquals(4, plan.assignments().size());
        assertEquals(2, plan.skippedAlreadyOnTarget());
        assertEquals(0, plan.skippedNoCapacity());

        Map<String, Integer> counts = new HashMap<>();
        for (MassTransferPlanner.Assignment a : plan.assignments()) {
            counts.merge(a.targetServer(), 1, Integer::sum);
        }
        // lobby-2 started at 0, lobby-1 at 2 -> 3 sent to lobby-2 (final 3), 1 sent to lobby-1 (final 3)!
        assertEquals(1, counts.getOrDefault("lobby-1", 0));
        assertEquals(3, counts.getOrDefault("lobby-2", 0));
        assertEquals(0, counts.getOrDefault("lobby-3", 0));
    }

    @Test
    void sendServerSelectorTransfersOnlyPlayersOnMatchingServer() {
        List<MassTransferPlanner.PlayerLocation> players = Arrays.asList(
                player("alice", "arena-1"),
                player("bob", "arena-2"),
                player("carol", "hub-1")
        );
        List<ConnectionTactics.Candidate> candidates = Arrays.asList(
                candidate("arena-1", "grp_arena", "balance", 1, 10, true, ProxyBackendRole.BACKEND),
                candidate("arena-2", "grp_arena", "balance", 1, 10, true, ProxyBackendRole.BACKEND),
                candidate("hub-1", "grp_hub", "balance", 1, 50, true, ProxyBackendRole.LOBBY)
        );

        MassTransferPlanner.Plan plan = MassTransferPlanner.plan(
                "server:arena-1",
                "hub-1",
                players,
                candidates,
                Collections.emptyList(),
                new ConnectionTactics.RoundRobinState());

        assertTrue(plan.isOk());
        assertEquals(1, plan.assignments().size());
        assertEquals("alice", plan.assignments().get(0).playerName());
        assertEquals("hub-1", plan.assignments().get(0).targetServer());
        assertEquals(0, plan.skippedAlreadyOnTarget());
    }

    @Test
    void sendGroupSelectorResolvesDisplayNameViaFleetGroups() {
        List<MassTransferPlanner.PlayerLocation> players = Arrays.asList(
                player("alice", "bw-1"),
                player("bob", "bw-2"),
                player("carol", "lobby-1")
        );
        List<ConnectionTactics.Candidate> candidates = Arrays.asList(
                candidate("bw-1", "grp_bw", "balance", 1, 16, true, ProxyBackendRole.BACKEND),
                candidate("bw-2", "grp_bw", "balance", 1, 16, true, ProxyBackendRole.BACKEND),
                candidate("lobby-1", "grp_lobby", "balance", 1, 50, true, ProxyBackendRole.LOBBY)
        );
        FleetGroupSnapshot bwGroup = new FleetGroupSnapshot(
                "grp_bw",
                "BedWars",
                "running",
                2,
                32,
                2,
                "online",
                Arrays.asList(
                        new FleetServerSnapshot("s1", "bw-1", null, null, "online", 1, 16, "grp_bw", "BedWars", true, "bw-1"),
                        new FleetServerSnapshot("s2", "bw-2", null, null, "online", 1, 16, "grp_bw", "BedWars", true, "bw-2")
                )
        );

        MassTransferPlanner.Plan plan = MassTransferPlanner.plan(
                "group:BedWars",
                "server:lobby-1",
                players,
                candidates,
                Collections.singletonList(bwGroup),
                new ConnectionTactics.RoundRobinState());

        assertTrue(plan.isOk());
        assertEquals(2, plan.assignments().size());
        assertEquals("lobby-1", plan.assignments().get(0).targetServer());
        assertEquals("lobby-1", plan.assignments().get(1).targetServer());
    }

    @Test
    void rejectsWhenNoHealthyTargetExistsInGroup() {
        List<MassTransferPlanner.PlayerLocation> players = Collections.singletonList(player("alice", "sky-1"));
        List<ConnectionTactics.Candidate> candidates = Arrays.asList(
                candidate("sky-1", "grp_sky", "balance", 1, 10, true, ProxyBackendRole.BACKEND),
                candidate("lobby-1", "grp_lobby", "balance", 20, 20, false, ProxyBackendRole.LOBBY)
        );

        MassTransferPlanner.Plan plan = MassTransferPlanner.plan(
                "all",
                "group:grp_lobby",
                players,
                candidates,
                Collections.emptyList(),
                new ConnectionTactics.RoundRobinState());

        assertFalse(plan.isOk());
        assertTrue(plan.error().contains("No healthy"));
    }

    private static MassTransferPlanner.PlayerLocation player(String name, String currentServer) {
        return new MassTransferPlanner.PlayerLocation(UUID.randomUUID(), name, currentServer);
    }

    private static ConnectionTactics.Candidate candidate(
            String name,
            String groupId,
            String strategy,
            int current,
            int max,
            boolean joinable,
            ProxyBackendRole role
    ) {
        return new ConnectionTactics.Candidate(name, groupId, strategy, current, max, joinable, true, role);
    }
}
