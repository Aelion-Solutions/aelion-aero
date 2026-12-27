package com.aelion.aero.common.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ConnectionTacticsTest {

    @Test
    void fillFirstPrefersFullerLobby() {
        List<ConnectionTactics.Candidate> members = Arrays.asList(
                candidate("a", 2),
                candidate("b", 5)
        );
        ConnectionTactics.Candidate got = ConnectionTactics.pickMember(
                members, "fill_first", "g1", null, new Random(1));
        assertNotNull(got);
        assertEquals("b", got.name());
    }

    @Test
    void balancePrefersEmptierLobby() {
        List<ConnectionTactics.Candidate> members = Arrays.asList(
                candidate("a", 4),
                candidate("b", 1)
        );
        ConnectionTactics.Candidate got = ConnectionTactics.pickMember(
                members, "balance", "g1", null, new Random(1));
        assertNotNull(got);
        assertEquals("b", got.name());
    }

    @Test
    void roundRobinCyclesByName() {
        ConnectionTactics.RoundRobinState rr = new ConnectionTactics.RoundRobinState();
        List<ConnectionTactics.Candidate> members = Arrays.asList(
                candidate("a", 0),
                candidate("b", 0),
                candidate("c", 0)
        );
        assertEquals("a", ConnectionTactics.pickMember(members, "round_robin", "g1", rr, new Random(1)).name());
        assertEquals("b", ConnectionTactics.pickMember(members, "round_robin", "g1", rr, new Random(1)).name());
        assertEquals("c", ConnectionTactics.pickMember(members, "round_robin", "g1", rr, new Random(1)).name());
        assertEquals("a", ConnectionTactics.pickMember(members, "round_robin", "g1", rr, new Random(1)).name());
    }

    @Test
    void pickInitialUsesGroupStrategy() {
        ConnectionTactics.RoundRobinState rr = new ConnectionTactics.RoundRobinState();
        List<ConnectionTactics.Candidate> candidates = Arrays.asList(
                new ConnectionTactics.Candidate(
                        "lobby-b", "grp", "round_robin", 0, 20, true, true, ProxyBackendRole.LOBBY),
                new ConnectionTactics.Candidate(
                        "lobby-a", "grp", "round_robin", 0, 20, true, true, ProxyBackendRole.LOBBY),
                new ConnectionTactics.Candidate(
                        "game", "other", "balance", 0, 20, true, true, ProxyBackendRole.BACKEND)
        );
        assertEquals("lobby-a", ConnectionTactics.pickInitialServer(candidates, null, rr, new Random(1)));
        assertEquals("lobby-b", ConnectionTactics.pickInitialServer(candidates, null, rr, new Random(1)));
    }

    @Test
    void pickInitialFallsBackWithoutGroupMetadata() {
        List<ConnectionTactics.Candidate> candidates = Arrays.asList(
                new ConnectionTactics.Candidate(
                        "lobby-z", "", "", 0, 20, true, true, ProxyBackendRole.LOBBY),
                new ConnectionTactics.Candidate(
                        "lobby-a", "", "", 0, 20, true, true, ProxyBackendRole.LOBBY)
        );
        assertEquals("lobby-z", ConnectionTactics.pickInitialServer(candidates, null, null, new Random(1)));
    }

    @Test
    void pickInitialReturnsNullWhenEmpty() {
        assertNull(ConnectionTactics.pickInitialServer(Collections.<ConnectionTactics.Candidate>emptyList(), null, null));
    }

    @Test
    void candidatesFromEnforcesLiveCapacityEvenWhenJoinableTrueAndRespectsDraining() {
        BackendEntry full = new BackendEntry("lobby-1", "127.0.0.1:25565", ProxyBackendRole.LOBBY);
        full.setGroupId("grp-a");
        full.setMaxPlayers(10);
        full.setJoinable(true);

        BackendEntry draining = new BackendEntry("lobby-2", "127.0.0.1:25566", ProxyBackendRole.LOBBY);
        draining.setGroupId("grp-a");
        draining.setMaxPlayers(10);
        draining.setJoinable(true);
        draining.setDraining(true);

        BackendEntry healthy = new BackendEntry("lobby-3", "127.0.0.1:25567", ProxyBackendRole.LOBBY);
        healthy.setGroupId("grp-a");
        healthy.setMaxPlayers(10);
        healthy.setJoinable(true);

        List<ConnectionTactics.Candidate> candidates = ConnectionTactics.candidatesFrom(
                Arrays.asList(full, draining, healthy),
                name -> "lobby-1".equals(name) ? 10 : 2
        );
        assertEquals(3, candidates.size());
        assertEquals(false, candidates.get(0).joinable());
        assertEquals(false, candidates.get(1).joinable());
        assertEquals(true, candidates.get(2).joinable());
        assertEquals("lobby-3", ConnectionTactics.pickInitialServer(candidates, null, null, new Random(1)));
    }

    @Test
    void pickInitialSpillsAcrossLobbyGroupsAndTryBeforeOverflow() {
        List<ConnectionTactics.Candidate> spillToGroupB = Arrays.asList(
                new ConnectionTactics.Candidate(
                        "lobby-a1", "grp-a", "balance", 20, 20, false, true, ProxyBackendRole.LOBBY),
                new ConnectionTactics.Candidate(
                        "lobby-b1", "grp-b", "balance", 3, 20, true, true, ProxyBackendRole.LOBBY)
        );
        assertEquals("lobby-b1",
                ConnectionTactics.pickInitialServer(spillToGroupB, null, null, new Random(1)));

        List<ConnectionTactics.Candidate> spillToTry = Arrays.asList(
                new ConnectionTactics.Candidate(
                        "lobby-a1", "grp-a", "balance", 20, 20, false, true, ProxyBackendRole.LOBBY),
                new ConnectionTactics.Candidate(
                        "try-1", "grp-try", "balance", 1, 20, true, true, ProxyBackendRole.TRY)
        );
        assertEquals("try-1",
                ConnectionTactics.pickInitialServer(spillToTry, null, null, new Random(1)));
    }

    @Test
    void pickInitialExcludesAllDyingServersInSet() {
        List<ConnectionTactics.Candidate> candidates = Arrays.asList(
                new ConnectionTactics.Candidate(
                        "lobby-1", "grp", "balance", 0, 20, true, true, ProxyBackendRole.LOBBY),
                new ConnectionTactics.Candidate(
                        "lobby-2", "grp", "balance", 1, 20, true, true, ProxyBackendRole.LOBBY),
                new ConnectionTactics.Candidate(
                        "lobby-3", "grp", "balance", 5, 20, true, true, ProxyBackendRole.LOBBY)
        );
        java.util.Set<String> removing = new java.util.HashSet<String>(Arrays.asList("lobby-1", "lobby-2"));
        assertEquals("lobby-3",
                ConnectionTactics.pickInitialServerExcluding(candidates, removing, null, new Random(1)));
    }

    @Test
    void pickInitialNeverLeaksIntoNonLobbyBackendsWhenNoLobbyOrTryAvailable() {
        List<ConnectionTactics.Candidate> onlyBackends = Arrays.asList(
                new ConnectionTactics.Candidate(
                        "arena-1", "bedwars", "balance", 0, 16, true, true, ProxyBackendRole.BACKEND),
                new ConnectionTactics.Candidate(
                        "maint-1", "dev", "balance", 0, 10, false, true, ProxyBackendRole.BACKEND)
        );
        assertNull(ConnectionTactics.pickInitialServer(onlyBackends, null, null, new Random(1)));
    }

    @Test
    void roundRobinStateEvictsOldScopesAtConfiguredBound() {
        ConnectionTactics.RoundRobinState rr = new ConnectionTactics.RoundRobinState();
        for (int i = 0; i < 5_000; i++) {
            int idx = rr.nextIndex("group-" + i, 3);
            assertTrue(idx >= 0 && idx < 3);
        }
        assertTrue(rr.size() <= ConnectionTactics.RoundRobinState.DEFAULT_MAX_SCOPES,
                "RoundRobinState must stay bounded, got size=" + rr.size());
    }

    private static ConnectionTactics.Candidate candidate(String name, int players) {
        return new ConnectionTactics.Candidate(
                name, "g1", "balance", players, 20, true, true, ProxyBackendRole.LOBBY);
    }
}
