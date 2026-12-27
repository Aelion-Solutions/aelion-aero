package com.aelion.aero.common.fleet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.FleetSnapshot;
import com.aelion.aero.common.api.ConditionalListResult;
import com.aelion.aero.common.api.CreateGroupRequest;
import com.aelion.aero.common.api.CreateGroupResponse;
import com.aelion.aero.common.api.CreateServerRequest;
import com.aelion.aero.common.api.CreateServerResponse;
import com.aelion.aero.common.api.GroupInfoResponse;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHealthResponse;
import com.aelion.aero.common.api.SelfStatusRequest;
import com.aelion.aero.common.api.ServerInfoResponse;
import com.aelion.aero.common.config.AeroConfig;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class FleetSnapshotListenerBusTest {

    @Test
    void listenerFiresOnChangedSnapshotAndSkipsHttp304AndUnchanged() {
        EtagStubClient client = new EtagStubClient();
        client.servers = Collections.singletonList(server("s1", "lobby-1", 2, "LOBBY"));
        client.serversEtag = "\"v1\"";
        client.groupsEtag = "\"g1\"";

        FleetSnapshotCache cache = new FleetSnapshotCache(
                () -> new AeroConfig("https://panel.example", "sid", "tok", AeroConfig.ControlConfig.disabled()),
                cfg -> client,
                (msg, err) -> {
                });

        List<FleetSnapshot> received = new ArrayList<>();
        Consumer<FleetSnapshot> listener = received::add;
        cache.addListener(listener);

        // Poll 1: initial 200 OK -> fires listener.
        cache.refresh();
        assertEquals(1, received.size());
        assertEquals(1, received.get(0).servers().size());
        assertEquals("LOBBY", received.get(0).servers().get(0).customState());
        assertTrue(received.get(0).fetchedAtMillis() > 0L);
        assertEquals(2L, cache.totalConditionalRequests());
        assertEquals(0L, cache.etagNotModifiedCount());
        assertEquals(0.0, cache.etagHitRatio(), 0.001);

        // Poll 2: both endpoints return 304 Not Modified -> listener must NOT fire.
        cache.refresh();
        assertEquals(1, received.size());
        assertEquals(4L, cache.totalConditionalRequests());
        assertEquals(2L, cache.etagNotModifiedCount());
        assertEquals(0.5, cache.etagHitRatio(), 0.001);

        // Poll 3: 200 OK with new ETag but identical payload -> listener must NOT fire.
        client.serversEtag = "\"v1-reissued\"";
        cache.refresh();
        assertEquals(1, received.size());

        // Poll 4: server transitions to INGAME with new player count -> listener MUST fire!
        client.servers = Collections.singletonList(server("s1", "lobby-1", 5, "INGAME"));
        client.serversEtag = "\"v2\"";
        cache.refresh();
        assertEquals(2, received.size());
        assertEquals("INGAME", received.get(1).servers().get(0).customState());
        assertEquals(5, received.get(1).servers().get(0).currentPlayers());

        // Unsubscribe works cleanly.
        cache.removeListener(listener);
        client.servers = Collections.singletonList(server("s1", "lobby-1", 6, "ENDING"));
        client.serversEtag = "\"v3\"";
        cache.refresh();
        assertEquals(2, received.size());
    }

    @Test
    void throwingListenerDoesNotBreakSiblingListeners() {
        EtagStubClient client = new EtagStubClient();
        client.servers = Collections.singletonList(server("s1", "alpha", 1, null));
        client.serversEtag = "\"v1\"";

        AtomicInteger warnings = new AtomicInteger();
        FleetSnapshotCache cache = new FleetSnapshotCache(
                () -> new AeroConfig("https://panel.example", "sid", "tok", AeroConfig.ControlConfig.disabled()),
                cfg -> client,
                (msg, err) -> warnings.incrementAndGet());

        AtomicInteger goodCalls = new AtomicInteger();
        cache.addListener(snap -> {
            throw new IllegalStateException("boom");
        });
        cache.addListener(snap -> goodCalls.incrementAndGet());

        cache.refresh();
        assertEquals(1, goodCalls.get());
        assertEquals(1, warnings.get());
    }

    @Test
    void slowListenerRunsOffAeroIoThreadAndListenerCountIsBounded() throws Exception {
        EtagStubClient client = new EtagStubClient();
        client.servers = Collections.singletonList(server("s1", "alpha", 1, null));
        client.serversEtag = "\"v1\"";

        FleetSnapshotCache cache = new FleetSnapshotCache(
                () -> new AeroConfig("https://panel.example", "sid", "tok", AeroConfig.ControlConfig.disabled()),
                cfg -> client,
                (msg, err) -> {},
                60_000L);

        java.util.concurrent.CountDownLatch listenerEntered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseListener = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<String> listenerThreadName =
                new java.util.concurrent.atomic.AtomicReference<String>();

        cache.addListener(snap -> {
            listenerThreadName.set(Thread.currentThread().getName());
            listenerEntered.countDown();
            try {
                releaseListener.await(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        try (com.aelion.aero.common.AeroIo io = new com.aelion.aero.common.AeroIo()) {
            cache.start(io);
            assertTrue(listenerEntered.await(3, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(listenerThreadName.get().startsWith("aero-fleet-listener-"),
                    "Listener must run off aero-io thread, was: " + listenerThreadName.get());

            // Prove aero-io is NOT stalled while the listener is blocked!
            java.util.concurrent.CountDownLatch ioTaskDone = new java.util.concurrent.CountDownLatch(1);
            io.executor().execute(ioTaskDone::countDown);
            assertTrue(ioTaskDone.await(2, java.util.concurrent.TimeUnit.SECONDS),
                    "aero-io thread must remain responsive while a listener is blocked");
            releaseListener.countDown();
            cache.stop();
        }

        // Listener cap enforced
        FleetSnapshotCache capped = new FleetSnapshotCache(
                () -> new AeroConfig("https://panel.example", "sid", "tok", AeroConfig.ControlConfig.disabled()),
                cfg -> client,
                (msg, err) -> {});
        for (int i = 0; i < FleetSnapshotCache.MAX_LISTENERS; i++) {
            final int id = i;
            capped.addListener(snap -> {
                if (id < 0) {
                    throw new AssertionError();
                }
            });
        }
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class,
                () -> capped.addListener(new Consumer<FleetSnapshot>() {
                    @Override
                    public void accept(FleetSnapshot snap) {
                    }
                }));
    }

    private static ServerInfoResponse server(String id, String name, int players, String customState) {
        ServerInfoResponse s = new ServerInfoResponse();
        s.setId(id);
        s.setName(name);
        s.setProxyName(name);
        s.setCurrentPlayers(players);
        s.setMaxPlayers(20);
        s.setJoinable(true);
        s.setCustomState(customState);
        return s;
    }

    private static final class EtagStubClient implements PanelClient {
        private List<ServerInfoResponse> servers = Collections.emptyList();
        private List<GroupInfoResponse> groups = Collections.emptyList();
        private String serversEtag;
        private String groupsEtag;

        @Override
        public ConditionalListResult<ServerInfoResponse> listServersConditional(String ifNoneMatch) {
            if (serversEtag != null && serversEtag.equals(ifNoneMatch)) {
                return ConditionalListResult.notModified(serversEtag);
            }
            return ConditionalListResult.modified(servers, serversEtag);
        }

        @Override
        public ConditionalListResult<GroupInfoResponse> listGroupsConditional(String ifNoneMatch) {
            if (groupsEtag != null && groupsEtag.equals(ifNoneMatch)) {
                return ConditionalListResult.notModified(groupsEtag);
            }
            return ConditionalListResult.modified(groups, groupsEtag);
        }

        @Override
        public PanelHealthResponse ping() {
            throw new UnsupportedOperationException();
        }

        @Override
        public ServerInfoResponse getServerInfo() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ServerInfoResponse> listServers() {
            return servers;
        }

        @Override
        public List<GroupInfoResponse> listGroups() {
            return groups;
        }

        @Override
        public CreateServerResponse createServer(CreateServerRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CreateGroupResponse createGroup(CreateGroupRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void postSelfStatus(SelfStatusRequest request) {
        }
    }
}
