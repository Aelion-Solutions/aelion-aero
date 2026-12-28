package com.aelion.aero.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.AeroIo;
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
import com.aelion.aero.common.fleet.LocalServerState;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class SelfStatusReporterDebounceTest {

    @Test
    void coalescesRapidLocalStateAndJoinableMutationsIntoSingleEarlyPush() throws Exception {
        AeroConfig cfg = new AeroConfig(
                "https://panel.example", "srv-1", "token-1", AeroConfig.ControlConfig.disabled());
        AtomicReference<AeroConfig> configRef = new AtomicReference<>(cfg);

        List<SelfStatusRequest> pushed = new CopyOnWriteArrayList<>();
        CountDownLatch firstPush = new CountDownLatch(1);
        CountDownLatch secondPush = new CountDownLatch(2);

        PanelClient stubClient = new StubStatusClient(req -> {
            pushed.add(req);
            firstPush.countDown();
            secondPush.countDown();
        });

        try (AeroIo io = new AeroIo()) {
            LocalServerState localState = new LocalServerState();
            SelfStatusReporter reporter = new SelfStatusReporter(
                    configRef,
                    () -> "BedWars Arena",
                    () -> 4,
                    () -> 16,
                    () -> new ServerTelemetryCollector.Snapshot(20.0, 20.0, 20.0, 4.5, 256L, 1024L),
                    () -> false,
                    localState,
                    c -> stubClient,
                    io,
                    Logger.getLogger("test"),
                    40L);
            localState.setOnChangeListener(reporter::triggerDebounced);

            // Two rapid consecutive updates should coalesce into ONE early push well under 1s.
            localState.setLocalState("ingame");
            localState.setLocalJoinable(false);

            assertTrue(firstPush.await(1, TimeUnit.SECONDS), "expected early debounced push");
            // Brief settle to prove no duplicate second push was emitted for the same burst.
            Thread.sleep(100L);
            assertEquals(1, pushed.size());
            SelfStatusRequest req1 = pushed.get(0);
            assertEquals("INGAME", req1.getCustomState());
            assertEquals(Boolean.FALSE, req1.getLocalJoinable());
            assertEquals(Boolean.FALSE, req1.getJoinable());
            assertEquals(4, req1.getCurrentPlayers());

            // Clearing both should coalesce into a second push restoring automatic joinability.
            localState.clearLocalState();
            localState.clearLocalJoinable();

            assertTrue(secondPush.await(1, TimeUnit.SECONDS), "expected second debounced push");
            Thread.sleep(100L);
            assertEquals(2, pushed.size());
            SelfStatusRequest req2 = pushed.get(1);
            assertNull(req2.getCustomState());
            assertEquals(Boolean.TRUE, req2.getLocalJoinable());
            assertEquals(Boolean.TRUE, req2.getJoinable());
            String req2Json = com.aelion.aero.common.json.AeroJson.mapper().writeValueAsString(req2);
            assertTrue(req2Json.contains("\"localJoinable\":true"),
                    "clearLocalJoinable must emit explicit localJoinable=true on wire: " + req2Json);
        }
    }

    @Test
    void retriesWithLatestStateWhenMutatedWhilePushInFlight() throws Exception {
        AeroConfig cfg = new AeroConfig(
                "https://panel.example", "srv-1", "token-1", AeroConfig.ControlConfig.disabled());
        AtomicReference<AeroConfig> configRef = new AtomicReference<>(cfg);

        List<SelfStatusRequest> pushed = new CopyOnWriteArrayList<>();
        CountDownLatch inFirstPush = new CountDownLatch(1);
        CountDownLatch releaseFirstPush = new CountDownLatch(1);
        CountDownLatch twoPushesDone = new CountDownLatch(2);

        PanelClient stubClient = new StubStatusClient(req -> {
            pushed.add(req);
            if (pushed.size() == 1) {
                inFirstPush.countDown();
                try {
                    releaseFirstPush.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            twoPushesDone.countDown();
        });

        try (AeroIo io = new AeroIo()) {
            LocalServerState localState = new LocalServerState();
            SelfStatusReporter reporter = new SelfStatusReporter(
                    configRef,
                    () -> "Arena",
                    () -> 2,
                    () -> 16,
                    () -> null,
                    () -> false,
                    localState,
                    c -> stubClient,
                    io,
                    Logger.getLogger("test"),
                    25L);
            localState.setOnChangeListener(reporter::triggerDebounced);

            localState.setLocalState("STARTING");
            assertTrue(inFirstPush.await(1, TimeUnit.SECONDS));

            // Mutate while the first HTTP POST is still in flight.
            localState.setLocalState("INGAME");
            localState.setLocalJoinable(false);
            releaseFirstPush.countDown();

            assertTrue(twoPushesDone.await(1, TimeUnit.SECONDS));
            assertEquals("STARTING", pushed.get(0).getCustomState());
            SelfStatusRequest latest = pushed.get(pushed.size() - 1);
            assertEquals("INGAME", latest.getCustomState());
            assertEquals(Boolean.FALSE, latest.getLocalJoinable());
        }
    }

    @Test
    void debouncedPushHonorsBackoffDuringPanelFailures() throws Exception {
        AeroConfig cfg = new AeroConfig(
                "https://panel.example", "srv-1", "token-1", AeroConfig.ControlConfig.disabled());
        AtomicReference<AeroConfig> configRef = new AtomicReference<>(cfg);

        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        CountDownLatch firstAttempt = new CountDownLatch(1);
        PanelClient failingClient = new StubStatusClient(req -> {
            attempts.incrementAndGet();
            firstAttempt.countDown();
            throw new com.aelion.aero.common.api.PanelApiException(503, "unavailable");
        });

        try (AeroIo io = new AeroIo()) {
            LocalServerState localState = new LocalServerState();
            SelfStatusReporter reporter = new SelfStatusReporter(
                    configRef,
                    () -> "Arena",
                    () -> 1,
                    () -> 16,
                    () -> null,
                    () -> false,
                    localState,
                    c -> failingClient,
                    io,
                    Logger.getLogger("test"),
                    15L);
            localState.setOnChangeListener(reporter::triggerDebounced);

            localState.setLocalState("STATE_A");
            assertTrue(firstAttempt.await(1, TimeUnit.SECONDS));

            // Rapidly alternate state while backoff is active; must NOT flood Panel!
            for (int i = 0; i < 6; i++) {
                localState.setLocalState(i % 2 == 0 ? "STATE_B" : "STATE_A");
                Thread.sleep(25L);
            }
            assertEquals(1, attempts.get(), "Debounced pushes must honor failure backoff instead of flooding");
        }
    }

    @Test
    void sustainedFlappingGameStateIsRateLimited() throws Exception {
        AeroConfig cfg = new AeroConfig(
                "https://panel.example", "srv-1", "token-1", AeroConfig.ControlConfig.disabled());
        AtomicReference<AeroConfig> configRef = new AtomicReference<>(cfg);
        java.util.concurrent.atomic.AtomicInteger pushes = new java.util.concurrent.atomic.AtomicInteger();
        PanelClient stubClient = new StubStatusClient(req -> pushes.incrementAndGet());

        try (AeroIo io = new AeroIo()) {
            LocalServerState localState = new LocalServerState();
            SelfStatusReporter reporter = new SelfStatusReporter(
                    configRef,
                    () -> "Arena",
                    () -> 4,
                    () -> 16,
                    () -> null,
                    () -> false,
                    localState,
                    c -> stubClient,
                    io,
                    Logger.getLogger("test"),
                    20L);
            localState.setOnChangeListener(reporter::triggerDebounced);

            // Rapidly toggle state every 25ms for ~800ms (~32 updates; without rate limit this would push ~20+ times)
            for (int i = 0; i < 32; i++) {
                localState.updateGameState(i % 2 == 0 ? "STATE_A" : "STATE_B", i % 2 == 0, "grp", "map" + i);
                Thread.sleep(25L);
            }
            assertTrue(pushes.get() >= 1, "Expected at least one status push");
            assertTrue(pushes.get() <= 6,
                    "Sustained state flapping must be rate-limited, got " + pushes.get() + " pushes");
        }
    }

    private static final class StubStatusClient implements PanelClient {
        private final java.util.function.Consumer<SelfStatusRequest> onPost;

        private StubStatusClient(java.util.function.Consumer<SelfStatusRequest> onPost) {
            this.onPost = onPost;
        }

        @Override
        public void postSelfStatus(SelfStatusRequest request) {
            onPost.accept(request);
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
            throw new UnsupportedOperationException();
        }

        @Override
        public List<GroupInfoResponse> listGroups() {
            throw new UnsupportedOperationException();
        }

        @Override
        public CreateServerResponse createServer(CreateServerRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CreateGroupResponse createGroup(CreateGroupRequest request) {
            throw new UnsupportedOperationException();
        }
    }
}
