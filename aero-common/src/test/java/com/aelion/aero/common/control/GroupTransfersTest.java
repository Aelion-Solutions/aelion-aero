package com.aelion.aero.common.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.GroupTransferResult;
import com.aelion.aero.api.GroupTransferResult.PlayerOutcome;
import com.aelion.aero.api.GroupTransferResult.Status;
import com.aelion.aero.common.config.AeroConfig;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class GroupTransfersTest {

    private final UUID leader = UUID.randomUUID();
    private final UUID ben = UUID.randomUUID();
    private final UUID cleo = UUID.randomUUID();
    private final List<UUID> party = Arrays.asList(leader, ben, cleo);

    private final Map<UUID, String> location = new HashMap<>();
    private final Map<String, int[]> servers = new LinkedHashMap<>();
    private final Map<UUID, CompletableFuture<Boolean>> connecting = new LinkedHashMap<>();
    private final SlotReservations reservations = new SlotReservations();
    private AeroConfig.JoinQueueConfig config = AeroConfig.JoinQueueConfig.defaults();
    private final FakeBridge bridge = new FakeBridge();
    private final JoinQueueService queue = new JoinQueueService(() -> config, bridge, reservations);
    private final GroupTransfers transfers = new GroupTransfers(bridge, reservations, queue);

    GroupTransfersTest() {
        for (UUID player : party) {
            location.put(player, "lobby-1");
        }
    }

    @Test
    void sendsEveryoneToTheServerWithRoomForAll() {
        servers.put("sky-1", new int[] {0, 2});
        servers.put("sky-2", new int[] {5, 8});

        CompletableFuture<GroupTransferResult> result = transfers.transferTogether(party, "skywars");

        assertEquals(3, reservations.counts().get("sky-2"));
        assertFalse(result.isDone());
        connecting.values().forEach(f -> f.complete(true));
        assertEquals(Status.CONNECTED, result.join().status());
        assertEquals("sky-2", result.join().server());
    }

    @Test
    void oneFailedConnectionLeavesTheRestAndFreesItsSlot() {
        servers.put("sky-1", new int[] {0, 8});
        CompletableFuture<GroupTransferResult> result = transfers.transferTogether(party, "skywars");

        connecting.get(leader).complete(true);
        connecting.get(ben).completeExceptionally(new IllegalStateException("timed out"));
        connecting.get(cleo).complete(true);

        assertEquals(Status.PARTIAL, result.join().status());
        assertEquals(PlayerOutcome.FAILED, result.join().players().get(ben));
        assertEquals(PlayerOutcome.CONNECTED, result.join().players().get(cleo));
        assertEquals(2, reservations.counts().get("sky-1"));
    }

    @Test
    void doubleClickJoinsTheRunningMove() {
        servers.put("sky-1", new int[] {0, 8});
        servers.put("sky-2", new int[] {0, 8});
        CompletableFuture<GroupTransferResult> first = transfers.transferTogether(party, "skywars");
        Map<UUID, CompletableFuture<Boolean>> started = new HashMap<>(connecting);

        CompletableFuture<GroupTransferResult> second = transfers.transferTogether(party, "skywars");

        assertEquals(started, connecting);
        assertEquals(1, reservations.counts().size());
        connecting.values().forEach(f -> f.complete(true));
        assertEquals(Status.CONNECTED, first.join().status());
        assertEquals(Status.CONNECTED, second.join().status());
        connecting.clear();
        transfers.transferTogether(party, "skywars");
        assertEquals(3, connecting.size(), "the next move starts normally");
    }

    @Test
    void moveToAnotherServerDoesNotGetTheResultOfTheRunningOne() {
        servers.put("sky-1", new int[] {0, 8});
        servers.put("bed-1", new int[] {0, 8});
        CompletableFuture<GroupTransferResult> first = transfers.connectTogether(party, "sky-1");
        connecting.get(leader).complete(true);
        location.put(leader, "sky-1");

        CompletableFuture<GroupTransferResult> second =
                transfers.connectTogether(Arrays.asList(leader, ben), "bed-1");
        connecting.get(leader).complete(true);
        connecting.get(ben).complete(true);

        assertFalse(first.isDone());
        assertEquals("bed-1", second.join().server());
        assertEquals(2, second.join().players().size());
    }

    @Test
    void queuesTogetherWhenNoServerFitsEveryone() {
        servers.put("sky-1", new int[] {6, 8});

        GroupTransferResult result = transfers.transferTogether(party, "skywars").join();

        assertEquals(Status.QUEUED, result.status());
        assertNull(result.server());
        assertEquals(PlayerOutcome.QUEUED, result.players().get(cleo));
        assertEquals(3, queue.totalQueued());
        assertTrue(connecting.isEmpty());
        assertTrue(reservations.counts().isEmpty());
    }

    @Test
    void reportsWhyNobodyMoved() {
        servers.put("duo-1", new int[] {0, 2});
        assertEquals(Status.TOO_LARGE, transfers.transferTogether(party, "skywars").join().status());

        servers.put("sky-1", new int[] {6, 8});
        config = new AeroConfig.JoinQueueConfig(false, 45, 200, 1500L);
        assertEquals(Status.NO_CAPACITY, transfers.transferTogether(party, "skywars").join().status());
        assertEquals(Status.NO_CAPACITY, transfers.transferTogether(party, " ").join().status());
    }

    @Test
    void offlinePlayersAreReportedAndNeedNoSlot() {
        servers.put("sky-1", new int[] {6, 8});
        location.remove(cleo);

        CompletableFuture<GroupTransferResult> result = transfers.transferTogether(party, "skywars");
        connecting.values().forEach(f -> f.complete(true));

        assertEquals(Status.PARTIAL, result.join().status());
        assertEquals(PlayerOutcome.OFFLINE, result.join().players().get(cleo));
        assertEquals(PlayerOutcome.CONNECTED, result.join().players().get(ben));
    }

    @Test
    void connectTogetherOnlyNeedsSlotsForThoseWhoMove() {
        servers.put("sky-1", new int[] {6, 8});
        location.put(leader, "sky-1");

        CompletableFuture<GroupTransferResult> result = transfers.connectTogether(party, "sky-1");

        assertEquals(new ArrayList<>(Arrays.asList(ben, cleo)), new ArrayList<>(connecting.keySet()));
        assertEquals(2, reservations.counts().get("sky-1"));
        connecting.values().forEach(f -> f.complete(true));
        assertEquals(Status.CONNECTED, result.join().status());
    }

    @Test
    void connectTogetherNeitherQueuesNorPicksAnotherServer() {
        servers.put("sky-1", new int[] {6, 8});
        servers.put("sky-2", new int[] {0, 8});

        assertEquals(Status.NO_CAPACITY, transfers.connectTogether(party, "sky-1").join().status());
        assertEquals(Status.NO_CAPACITY, transfers.connectTogether(party, "gone").join().status());
        assertEquals(0, queue.totalQueued());
        assertTrue(connecting.isEmpty());
    }

    private final class FakeBridge implements GroupTransfers.Bridge {
        @Override
        public ConnectionTactics.Candidate findServer(String name, Map<String, Integer> held) {
            int[] s = servers.get(name);
            if (s == null) {
                return null;
            }
            int players = s[0] + held.getOrDefault(name, 0);
            return new ConnectionTactics.Candidate(name, "skywars", "balance", players, s[1],
                    players < s[1], true, ProxyBackendRole.BACKEND);
        }

        @Override
        public CompletableFuture<Boolean> connect(UUID playerId, String serverName) {
            CompletableFuture<Boolean> future = new CompletableFuture<>();
            connecting.put(playerId, future);
            return future;
        }

        @Override
        public List<ConnectionTactics.Candidate> joinableCandidatesForGroup(
                String groupKey, Map<String, Integer> held) {
            List<ConnectionTactics.Candidate> out = new ArrayList<>();
            for (String name : servers.keySet()) {
                ConnectionTactics.Candidate c = findServer(name, held);
                if (c.joinable()) {
                    out.add(c);
                }
            }
            return out;
        }

        @Override
        public int largestServerInGroup(String groupKey) {
            return servers.values().stream().mapToInt(s -> s[1]).max().orElse(0);
        }

        @Override
        public String currentServer(UUID playerId) {
            return location.get(playerId);
        }

        @Override
        public boolean isPlayerOnline(UUID playerId) {
            return location.containsKey(playerId);
        }

        @Override
        public boolean transferPlayer(UUID playerId, String serverName) {
            return true;
        }

        @Override
        public void sendActionBar(UUID playerId, String text) {
        }

        @Override
        public void sendChat(UUID playerId, String legacyText) {
        }
    }
}
