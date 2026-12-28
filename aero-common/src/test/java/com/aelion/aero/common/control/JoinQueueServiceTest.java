package com.aelion.aero.common.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.config.AeroConfig;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class JoinQueueServiceTest {

    @Test
    void fifoDequeueAndEvenDistributionWhenBackendsArrive() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        FakeBridge bridge = new FakeBridge();
        AeroConfig.JoinQueueConfig cfg = new AeroConfig.JoinQueueConfig(true, 45, 200, 1500L);
        JoinQueueService queue = new JoinQueueService(() -> cfg, bridge, clock::get, new Random(1L));

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        UUID p4 = UUID.randomUUID();
        bridge.online.addAll(Arrays.asList(p1, p2, p3, p4));

        // 0 joinable servers -> all 4 players enqueue FIFO
        JoinQueueService.EnqueueResult r1 = queue.enqueue(p1, "skywars");
        JoinQueueService.EnqueueResult r2 = queue.enqueue(p2, "skywars");
        JoinQueueService.EnqueueResult r3 = queue.enqueue(p3, "skywars");
        JoinQueueService.EnqueueResult r4 = queue.enqueue(p4, "skywars");

        assertEquals(JoinQueueService.EnqueueStatus.QUEUED, r1.status());
        assertEquals(1, r1.position());
        assertEquals(2, r2.position());
        assertEquals(3, r3.position());
        assertEquals(4, r4.position());
        assertEquals(4, queue.totalQueued());
        assertEquals(1, queue.activeGroupCount());

        // Initial action bar sent with exact format
        assertTrue(bridge.actionBars.get(p1).contains("Queued for skywars (#1) — waiting for server..."));

        // Two newly joinable backends arrive with capacity 2 each (balance distribution):
        // p1 -> sky-1, p2 -> sky-2, p3 -> sky-1 (capacity 2 reached? let's test capacity 1 + 2 = 3!)
        bridge.serversByGroup.put("skywars", Arrays.asList(
                new ServerSpec("sky-1", "skywars", "balance", 0, 1, true),
                new ServerSpec("sky-2", "skywars", "balance", 0, 2, true)));

        int moved = queue.onBackendsUpdated();
        assertEquals(3, moved);
        assertEquals(3, bridge.transfers.size());
        // Strict FIFO order: p1, p2, p3 transferred; p4 still waiting at #1
        assertEquals(p1, bridge.transfers.get(0).playerId);
        assertEquals(p2, bridge.transfers.get(1).playerId);
        assertEquals(p3, bridge.transfers.get(2).playerId);
        // Balanced spread: sky-1 got 1 (full), sky-2 got 2 (full)
        long onSky1 = bridge.transfers.stream().filter(t -> "sky-1".equals(t.server)).count();
        long onSky2 = bridge.transfers.stream().filter(t -> "sky-2".equals(t.server)).count();
        assertEquals(1, onSky1);
        assertEquals(2, onSky2);

        // p4 remains queued at position #1
        assertEquals(1, queue.totalQueued());
        JoinQueueService.QueuePosition pos4 = queue.positionOf(p4);
        assertNotNull(pos4);
        assertEquals(1, pos4.position());

        // Another server arrives -> p4 dequeued and empty group map pruned
        bridge.serversByGroup.put("skywars", Collections.singletonList(
                new ServerSpec("sky-3", "skywars", "balance", 0, 10, true)));
        assertEquals(1, queue.onBackendsUpdated());
        assertEquals(p4, bridge.transfers.get(3).playerId);
        assertEquals("sky-3", bridge.transfers.get(3).server);
        assertEquals(0, queue.totalQueued());
        assertEquals(0, queue.activeGroupCount());
    }

    @Test
    void timeoutExpiresPlayersAndNotifiesWithZeroLeaks() {
        AtomicLong clock = new AtomicLong(10_000L);
        FakeBridge bridge = new FakeBridge();
        AeroConfig.JoinQueueConfig cfg = new AeroConfig.JoinQueueConfig(true, 10, 200, 1500L);
        JoinQueueService queue = new JoinQueueService(() -> cfg, bridge, clock::get, new Random(1L));

        UUID p1 = UUID.randomUUID();
        bridge.online.add(p1);
        queue.enqueue(p1, "bedwars");
        assertEquals(1, bridge.actionBars.get(p1).size());

        // Before actionbar interval -> no duplicate bar
        clock.addAndGet(1000L);
        queue.tick();
        assertEquals(1, bridge.actionBars.get(p1).size());

        // After actionbar interval -> periodic bar sent
        clock.addAndGet(600L);
        queue.tick();
        assertEquals(2, bridge.actionBars.get(p1).size());
        assertEquals("Queued for bedwars (#1) — waiting for server...", bridge.actionBars.get(p1).get(1));

        // After maxWaitSeconds (10s total) -> expired, removed, chat notice sent, zero leaks
        clock.addAndGet(9_000L);
        queue.tick();
        assertFalse(queue.isQueued(p1));
        assertEquals(0, queue.totalQueued());
        assertEquals(0, queue.activeGroupCount());
        assertTrue(bridge.chats.get(p1).stream().anyMatch(m -> m.contains("timed out")));
    }

    @Test
    void disconnectServerSwitchAndLeaveCommandCleanUpWithoutLeaks() {
        AtomicLong clock = new AtomicLong(50_000L);
        FakeBridge bridge = new FakeBridge();
        AeroConfig.JoinQueueConfig cfg = new AeroConfig.JoinQueueConfig(true, 45, 200, 1500L);
        JoinQueueService queue = new JoinQueueService(() -> cfg, bridge, clock::get, new Random(1L));

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        bridge.online.addAll(Arrays.asList(p1, p2, p3));

        queue.enqueue(p1, "uhc");
        queue.enqueue(p2, "uhc");
        queue.enqueue(p3, "uhc");
        assertEquals(3, queue.queuedCountForGroup("uhc"));

        // Disconnect p1 silently
        assertEquals("uhc", queue.removePlayer(p1, JoinQueueService.RemovalReason.DISCONNECT));
        assertFalse(queue.isQueued(p1));
        assertEquals(1, queue.positionOf(p2).position());
        assertEquals(2, queue.positionOf(p3).position());

        // Manual server switch removes p2 and notifies
        assertEquals("uhc", queue.removePlayer(p2, JoinQueueService.RemovalReason.SERVER_SWITCH));
        assertFalse(queue.isQueued(p2));
        assertTrue(bridge.chats.get(p2).stream().anyMatch(m -> m.contains("Removed from queue")));

        // /ae queue leave removes p3 and prunes empty group bucket
        assertEquals("uhc", queue.removePlayer(p3, JoinQueueService.RemovalReason.LEAVE_COMMAND));
        assertNull(queue.removePlayer(p3, JoinQueueService.RemovalReason.LEAVE_COMMAND));
        assertEquals(0, queue.totalQueued());
        assertEquals(0, queue.activeGroupCount());
    }

    @Test
    void enforcesMaxQueueSizeCapAndDisabledSettingAndGroupMove() {
        AtomicLong clock = new AtomicLong(1_000L);
        FakeBridge bridge = new FakeBridge();
        AeroConfig.JoinQueueConfig capped = new AeroConfig.JoinQueueConfig(true, 45, 2, 1500L);
        JoinQueueService queue = new JoinQueueService(() -> capped, bridge, clock::get, new Random(1L));

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        bridge.online.addAll(Arrays.asList(p1, p2, p3));

        assertEquals(JoinQueueService.EnqueueStatus.QUEUED, queue.enqueue(p1, "g1").status());
        // Re-enqueue same group keeps position #1
        JoinQueueService.EnqueueResult dup = queue.enqueue(p1, "G1");
        assertEquals(JoinQueueService.EnqueueStatus.ALREADY_QUEUED, dup.status());
        assertEquals(1, dup.position());

        assertEquals(JoinQueueService.EnqueueStatus.QUEUED, queue.enqueue(p2, "g1").status());

        // 3rd player rejected by maxQueueSize=2
        JoinQueueService.EnqueueResult full = queue.enqueue(p3, "g2");
        assertEquals(JoinQueueService.EnqueueStatus.QUEUE_FULL, full.status());
        assertEquals(2, full.maxQueueSize());
        assertFalse(queue.isQueued(p3));

        // Moving p1 to g2 removes them from g1 cleanly without leaking g1 or duplicating p1
        assertEquals(JoinQueueService.EnqueueStatus.QUEUED, queue.enqueue(p1, "g2").status());
        assertEquals(1, queue.queuedCountForGroup("g1"));
        assertEquals(1, queue.queuedCountForGroup("g2"));
        assertEquals(2, queue.totalQueued());

        // Disabled config rejects enqueue
        AeroConfig.JoinQueueConfig disabled = new AeroConfig.JoinQueueConfig(false, 45, 200, 1500L);
        JoinQueueService disabledQueue = new JoinQueueService(() -> disabled, bridge, clock::get, new Random(1L));
        assertEquals(JoinQueueService.EnqueueStatus.DISABLED, disabledQueue.enqueue(p3, "g1").status());
    }

    @Test
    void rejectsUnknownGroupsCanonicalizesGroupIdAndNameAndSanitizesDisplay() {
        AtomicLong clock = new AtomicLong(10_000L);
        FakeBridge bridge = new FakeBridge();
        bridge.canonicalGroups.put("bedwars", "grp_bw");
        bridge.canonicalGroups.put("grp_bw", "grp_bw");
        bridge.displayNames.put("bedwars", "§cBedWars\n§lSpoof");
        bridge.displayNames.put("grp_bw", "§cBedWars\n§lSpoof");

        AeroConfig.JoinQueueConfig cfg = new AeroConfig.JoinQueueConfig(true, 10, 5, 1500L);
        JoinQueueService queue = new JoinQueueService(() -> cfg, bridge, clock::get, new Random(1L));

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        bridge.online.addAll(Arrays.asList(p1, p2, p3));

        // Non-existent group rejected BEFORE consuming any queue slot
        assertEquals(JoinQueueService.EnqueueStatus.INVALID, queue.enqueue(p1, "non-existent").status());
        assertEquals(0, queue.totalQueued());

        // Enqueue via groupName and via groupId land in the SAME canonical FIFO deque
        JoinQueueService.EnqueueResult r1 = queue.enqueue(p1, "bedwars");
        JoinQueueService.EnqueueResult r2 = queue.enqueue(p2, "grp_bw");
        assertEquals(JoinQueueService.EnqueueStatus.QUEUED, r1.status());
        assertEquals(1, r1.position());
        assertEquals(JoinQueueService.EnqueueStatus.QUEUED, r2.status());
        assertEquals(2, r2.position());
        assertEquals(1, queue.activeGroupCount());
        assertEquals(2, queue.queuedCountForGroup("bedwars"));
        assertEquals(2, queue.queuedCountForGroup("grp_bw"));

        // ActionBar and timeout chat have § and newlines stripped from displayGroup
        String bar = bridge.actionBars.get(p1).get(0);
        assertFalse(bar.contains("§"));
        assertFalse(bar.contains("\n"));
        assertTrue(bar.contains("BedWars Spoof"));

        clock.addAndGet(15_000L);
        queue.tick();
        String timeoutMsg = bridge.chats.get(p1).get(0);
        assertFalse(timeoutMsg.contains("\n"));
        assertFalse(timeoutMsg.contains("§cBedWars"));
    }

    @Test
    void expiredHeadIsEvictedInlineWithoutBlockingValidWaitersAndInFlightPreventsOverAllocation() {
        AtomicLong clock = new AtomicLong(100_000L);
        FakeBridge bridge = new FakeBridge();
        AeroConfig.JoinQueueConfig cfg = new AeroConfig.JoinQueueConfig(true, 10, 200, 1500L);
        SlotReservations slots = new SlotReservations(clock::get, 5_000L);
        JoinQueueService queue = new JoinQueueService(() -> cfg, bridge, clock::get, new Random(1L), slots);

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        bridge.online.addAll(Arrays.asList(p1, p2, p3));

        queue.enqueue(p1, "skywars");
        clock.addAndGet(5_000L);
        queue.enqueue(p2, "skywars");
        queue.enqueue(p3, "skywars");

        // Advance past p1's 10s TTL (at 111s), while p2 and p3 are still valid (expire at 115s)
        clock.addAndGet(6_000L);
        // Backend arrives with capacity 1 (live count stays 0 while transfer is in flight!)
        bridge.serversByGroup.put("skywars", Collections.singletonList(
                new ServerSpec("sky-1", "skywars", "balance", 0, 1, true)));

        // Flush MUST evict expired p1 inline AND immediately transfer valid p2 (not break on p1!)
        int moved = queue.flushGroup("skywars");
        assertEquals(1, moved);
        assertEquals(1, bridge.transfers.size());
        assertEquals(p2, bridge.transfers.get(0).playerId);
        assertTrue(bridge.chats.get(p1).stream().anyMatch(m -> m.contains("timed out")));

        // Immediate second flush while p2's transfer is still in flight (live players still 0)
        // MUST NOT over-allocate p3 onto full sky-1!
        assertEquals(0, queue.flushGroup("skywars"));
        assertEquals(1, bridge.transfers.size());
        assertTrue(queue.isQueued(p3));

        // Once reservation TTL expires (or the slot is released), next flush proceeds
        slots.failed(p2, "sky-1");
        assertEquals(1, queue.flushGroup("skywars"));
        assertEquals(p3, bridge.transfers.get(1).playerId);
    }

    @Test
    void partyLeavesTheQueueTogetherOnceOneServerFitsEveryone() {
        PartyFixture f = new PartyFixture();
        f.servers(new ServerSpec("sky-1", "skywars", "balance", 6, 8, true),
                new ServerSpec("sky-2", "skywars", "balance", 6, 8, true));

        assertTrue(f.queue.enqueueTogether(f.party, "skywars").isQueued());
        assertTrue(f.bridge.transfers.isEmpty(), "4 free slots on two servers do not fit a party of 3");

        f.servers(new ServerSpec("sky-1", "skywars", "balance", 6, 8, true),
                new ServerSpec("sky-2", "skywars", "balance", 5, 8, true));
        f.queue.tick();

        assertEquals(3, f.bridge.transfers.size());
        for (TransferRecord t : f.bridge.transfers) {
            assertEquals("sky-2", t.server);
        }
        assertEquals(0, f.queue.totalQueued());
    }

    @Test
    void soloPlayersPassAWaitingPartyOnlyForALimitedTime() {
        PartyFixture f = new PartyFixture();
        f.servers(new ServerSpec("sky-1", "skywars", "balance", 6, 8, true));
        f.queue.enqueueTogether(f.party, "skywars");

        assertEquals(JoinQueueService.EnqueueStatus.TRANSFERRED_IMMEDIATELY,
                f.queue.enqueue(f.solo(), "skywars").status());
        assertFalse(f.queue.holdsSlotsForParty("skywars"));

        f.clock.addAndGet(15_000L);
        assertTrue(f.queue.holdsSlotsForParty("skywars"));
        assertTrue(f.queue.enqueue(f.solo(), "skywars").isQueued(), "the free slot is held for the party");
    }

    @Test
    void waitWithoutAnyFreeSlotDoesNotUseUpThePassingTime() {
        PartyFixture f = new PartyFixture();
        f.queue.enqueueTogether(f.party, "skywars");
        f.clock.addAndGet(20_000L);
        f.servers(new ServerSpec("sky-1", "skywars", "balance", 6, 8, true));

        assertEquals(JoinQueueService.EnqueueStatus.TRANSFERRED_IMMEDIATELY,
                f.queue.enqueue(f.solo(), "skywars").status());
    }

    @Test
    void partyShrinksWhenAMemberLeavesAndEndsWhenTheLeaderDoes() {
        PartyFixture f = new PartyFixture();
        f.queue.enqueueTogether(f.party, "skywars");
        UUID leader = f.party.get(0);
        UUID member = f.party.get(1);
        UUID last = f.party.get(2);

        f.queue.removePlayer(member, JoinQueueService.RemovalReason.DISCONNECT);
        assertEquals(2, f.queue.totalQueued());
        assertTrue(f.queue.isQueued(leader));

        f.queue.removePlayer(leader, JoinQueueService.RemovalReason.LEAVE_COMMAND);
        assertEquals(0, f.queue.totalQueued());
        assertEquals(0, f.queue.activeGroupCount());
        assertTrue(f.bridge.chats.get(last).get(0).contains("Removed from queue"));
        assertNull(f.bridge.chats.get(leader));
    }

    @Test
    void partyBiggerThanEveryServerIsToldInsteadOfWaiting() {
        PartyFixture f = new PartyFixture();
        f.queue.enqueueTogether(f.party, "skywars");
        f.bridge.largestServer = 2;
        f.servers(new ServerSpec("duo-1", "skywars", "balance", 0, 2, true));

        f.queue.tick();

        assertEquals(0, f.queue.totalQueued());
        assertTrue(f.bridge.chats.get(f.party.get(2)).get(0).contains("too big"));
    }

    @Test
    void partyMembersCountAgainstTheQueueLimits() {
        PartyFixture f = new PartyFixture();
        f.config = new AeroConfig.JoinQueueConfig(true, 45, 2, 1500L);

        assertEquals(JoinQueueService.EnqueueStatus.QUEUE_FULL,
                f.queue.enqueueTogether(f.party, "skywars").status());
        assertEquals(0, f.queue.totalQueued());
    }

    @Test
    void waitingForAnotherServerDoesNotBlockTheOwnOne() {
        PartyFixture f = new PartyFixture();
        for (UUID player : f.party) {
            f.bridge.locations.put(player, "sky-1");
        }
        f.servers(new ServerSpec("sky-1", "skywars", "balance", 3, 8, true));
        f.queue.enqueueTogether(f.party, "skywars");
        f.clock.addAndGet(20_000L);
        f.queue.tick();

        assertEquals(3, f.queue.totalQueued());
        assertFalse(f.queue.holdsSlotsForParty("skywars"));
        assertEquals(JoinQueueService.EnqueueStatus.TRANSFERRED_IMMEDIATELY,
                f.queue.enqueue(f.solo(), "skywars").status());
    }

    @Test
    void singlePlayerOnTheOnlyServerKeepsWaitingForAnother() {
        PartyFixture f = new PartyFixture();
        UUID solo = f.solo();
        f.bridge.locations.put(solo, "sky-1");
        f.servers(new ServerSpec("sky-1", "skywars", "balance", 1, 8, true));

        assertTrue(f.queue.enqueue(solo, "skywars").isQueued());
        assertTrue(f.queue.isQueued(solo));
    }

    @Test
    void membersAreToldWhenTheLeaderQueuesElsewhereWithoutThem() {
        PartyFixture f = new PartyFixture();
        f.queue.enqueueTogether(f.party, "skywars");

        f.queue.enqueue(f.party.get(0), "bedwars");

        assertEquals(1, f.queue.totalQueued());
        assertTrue(f.bridge.chats.get(f.party.get(1)).get(0).contains("Removed from queue for §fskywars"));
    }

    private static final class PartyFixture {
        final AtomicLong clock = new AtomicLong(1_000_000L);
        final FakeBridge bridge = new FakeBridge();
        final List<UUID> party = Arrays.asList(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        AeroConfig.JoinQueueConfig config = new AeroConfig.JoinQueueConfig(true, 45, 200, 1500L);
        final JoinQueueService queue =
                new JoinQueueService(() -> config, bridge, clock::get, new Random(1L));

        PartyFixture() {
            bridge.online.addAll(party);
        }

        UUID solo() {
            UUID id = UUID.randomUUID();
            bridge.online.add(id);
            return id;
        }

        void servers(ServerSpec... specs) {
            bridge.serversByGroup.put("skywars", Arrays.asList(specs));
        }
    }

    private static final class ServerSpec {
        final String name;
        final String group;
        final String dist;
        final int current;
        final int max;
        final boolean joinable;

        ServerSpec(String name, String group, String dist, int current, int max, boolean joinable) {
            this.name = name;
            this.group = group;
            this.dist = dist;
            this.current = current;
            this.max = max;
            this.joinable = joinable;
        }
    }

    private static final class TransferRecord {
        final UUID playerId;
        final String server;

        TransferRecord(UUID playerId, String server) {
            this.playerId = playerId;
            this.server = server;
        }
    }

    private static final class FakeBridge implements JoinQueueService.Bridge {
        final Set<UUID> online = new HashSet<UUID>();
        final Map<String, List<ServerSpec>> serversByGroup = new HashMap<String, List<ServerSpec>>();
        final Map<String, String> canonicalGroups = new HashMap<String, String>();
        final Map<String, String> displayNames = new HashMap<String, String>();
        final List<TransferRecord> transfers = new ArrayList<TransferRecord>();
        final Map<UUID, List<String>> actionBars = new HashMap<UUID, List<String>>();
        final Map<UUID, List<String>> chats = new HashMap<UUID, List<String>>();
        final Map<UUID, String> locations = new HashMap<UUID, String>();
        int largestServer;

        @Override
        public String currentServer(UUID playerId) {
            return locations.get(playerId);
        }

        @Override
        public int largestServerInGroup(String groupKey) {
            return largestServer;
        }

        @Override
        public String resolveCanonicalGroupKey(String groupKey) {
            if (canonicalGroups.isEmpty()) {
                return groupKey == null ? null : groupKey.trim();
            }
            return groupKey == null ? null : canonicalGroups.get(groupKey.trim().toLowerCase());
        }

        @Override
        public String resolveDisplayGroupName(String groupKey) {
            if (displayNames.isEmpty()) {
                return groupKey == null ? "" : groupKey.trim();
            }
            String found = groupKey == null ? null : displayNames.get(groupKey.trim().toLowerCase());
            return found != null ? found : (groupKey == null ? "" : groupKey.trim());
        }

        @Override
        public boolean isPlayerOnline(UUID playerId) {
            return online.contains(playerId);
        }

        @Override
        public boolean transferPlayer(UUID playerId, String serverName) {
            transfers.add(new TransferRecord(playerId, serverName));
            return true;
        }

        @Override
        public void sendActionBar(UUID playerId, String text) {
            actionBars.computeIfAbsent(playerId, k -> new ArrayList<String>()).add(text);
        }

        @Override
        public void sendChat(UUID playerId, String legacyText) {
            chats.computeIfAbsent(playerId, k -> new ArrayList<String>()).add(legacyText);
        }

        @Override
        public List<ConnectionTactics.Candidate> joinableCandidatesForGroup(
                String groupKey,
                Map<String, Integer> virtualAdded
        ) {
            List<ServerSpec> specs = serversByGroup.get(groupKey.toLowerCase());
            if (specs == null) {
                return Collections.emptyList();
            }
            List<ConnectionTactics.Candidate> out = new ArrayList<ConnectionTactics.Candidate>();
            for (ServerSpec s : specs) {
                int extra = virtualAdded.getOrDefault(s.name.toLowerCase(), 0);
                int effective = s.current + extra;
                boolean canJoin = s.joinable && effective < s.max;
                if (canJoin) {
                    out.add(new ConnectionTactics.Candidate(
                            s.name, s.group, s.dist, effective, s.max, true, true, ProxyBackendRole.BACKEND));
                }
            }
            return out;
        }
    }
}
