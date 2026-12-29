package com.aelion.aero.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.bukkit.module.BukkitModulePlatform;
import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.ControlApi;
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
import com.aelion.aero.common.config.ReadinessGateConfig;
import com.aelion.aero.common.fleet.LocalServerState;
import com.aelion.aero.common.json.AeroJson;
import com.aelion.aero.common.module.ModuleManager;
import com.aelion.aero.common.readiness.ReadinessSnapshot;
import com.aelion.aero.common.readiness.ReadinessState;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BukkitReadinessGateTest {

    @Test
    void blocksPreLoginAndLoginWhilePendingAndFailedAndHonorsShutdownVsBlockAction() throws Exception {
        AtomicLong clock = new AtomicLong(5_000L);
        AtomicInteger statusPushes = new AtomicInteger();
        AtomicInteger shutdownCalls = new AtomicInteger();

        ReadinessGateConfig shutdownCfg = new ReadinessGateConfig(
                true,
                Collections.singletonList("Vault"),
                Collections.singletonList("arena"),
                30,
                ReadinessGateConfig.ActionOnFailure.SHUTDOWN,
                true,
                "<click:run_command:/op><red>Still starting",
                "<hover:show_text:bad><red>Startup failed");

        BukkitReadinessGate gate = new BukkitReadinessGate(
                null,
                Logger.getLogger("test"),
                shutdownCfg,
                clock::get,
                "Vault"::equals,
                statusPushes::incrementAndGet,
                () -> null,
                snap -> shutdownCalls.incrementAndGet());

        // PENDING: AsyncPlayerPreLoginEvent and PlayerLoginEvent are disallowed with sanitized message
        AsyncPlayerPreLoginEvent prePending = new AsyncPlayerPreLoginEvent(
                "Steve", InetAddress.getByName("127.0.0.1"), UUID.randomUUID());
        gate.onAsyncPlayerPreLogin(prePending);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, prePending.getLoginResult());
        assertTrue(prePending.getKickMessage().contains("Still starting"));
        assertFalse(prePending.getKickMessage().contains("click:"));

        PlayerLoginEvent loginPending = new PlayerLoginEvent(
                stubPlayer("Steve"), "localhost", InetAddress.getByName("127.0.0.1"));
        gate.onPlayerLogin(loginPending);
        assertEquals(PlayerLoginEvent.Result.KICK_OTHER, loginPending.getResult());
        assertTrue(loginPending.getKickMessage().contains("Still starting"));

        // Post-enable tick verifies Vault, still waiting on "arena" signal
        gate.onPostEnableTick();
        assertEquals(ReadinessState.PENDING, gate.state());

        // Signal flips READY -> logins allowed, status push triggered
        gate.markReady("arena");
        assertEquals(ReadinessState.READY, gate.state());
        assertEquals(1, statusPushes.get());

        AsyncPlayerPreLoginEvent preReady = new AsyncPlayerPreLoginEvent(
                "Alex", InetAddress.getByName("127.0.0.1"), UUID.randomUUID());
        gate.onAsyncPlayerPreLogin(preReady);
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, preReady.getLoginResult());

        PlayerLoginEvent loginReady = new PlayerLoginEvent(
                stubPlayer("Alex"), "localhost", InetAddress.getByName("127.0.0.1"));
        gate.onPlayerLogin(loginReady);
        assertEquals(PlayerLoginEvent.Result.ALLOWED, loginReady.getResult());

        // PluginDisableEvent for required plugin trips FAILED -> shutdown callback fires once
        gate.onPluginDisable(new PluginDisableEvent(stubPlugin("Vault")));
        assertEquals(ReadinessState.FAILED, gate.state());
        assertEquals(2, statusPushes.get());
        assertEquals(1, shutdownCalls.get());

        AsyncPlayerPreLoginEvent preFailed = new AsyncPlayerPreLoginEvent(
                "Bob", InetAddress.getByName("127.0.0.1"), UUID.randomUUID());
        gate.onAsyncPlayerPreLogin(preFailed);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, preFailed.getLoginResult());
        assertTrue(preFailed.getKickMessage().contains("Startup failed"));
        assertFalse(preFailed.getKickMessage().contains("hover:"));

        // ActionOnFailure.BLOCK must NOT invoke shutdown callback
        AtomicInteger blockShutdownCalls = new AtomicInteger();
        ReadinessGateConfig blockCfg = new ReadinessGateConfig(
                true,
                Collections.singletonList("MissingPlugin"),
                Collections.<String>emptyList(),
                30,
                ReadinessGateConfig.ActionOnFailure.BLOCK,
                true,
                null,
                null);
        BukkitReadinessGate blockGate = new BukkitReadinessGate(
                null,
                Logger.getLogger("test"),
                blockCfg,
                clock::get,
                name -> false,
                statusPushes::incrementAndGet,
                () -> null,
                snap -> blockShutdownCalls.incrementAndGet());
        blockGate.onPostEnableTick();
        assertEquals(ReadinessState.FAILED, blockGate.state());
        assertEquals(0, blockShutdownCalls.get());
    }

    @Test
    void selfStatusReporterForcesLocalJoinableFalseWhenPendingOrFailedAndEmitsReadinessFields() throws Exception {
        AeroConfig cfg = new AeroConfig(
                "https://panel.example", "srv-1", "token-1", AeroConfig.ControlConfig.disabled());
        AtomicReference<AeroConfig> configRef = new AtomicReference<>(cfg);
        LocalServerState localState = new LocalServerState();
        // Even if a plugin explicitly sets localJoinable=true, PENDING/FAILED MUST force false!
        localState.setLocalJoinable(true);

        List<SelfStatusRequest> pushed = new CopyOnWriteArrayList<>();
        AtomicReference<CountDownLatch> nextPush = new AtomicReference<>(new CountDownLatch(1));

        PanelClient stubClient = new StubStatusClient(req -> {
            pushed.add(req);
            nextPush.get().countDown();
        });

        AtomicReference<SelfStatusReporter> reporterRef = new AtomicReference<>();
        ReadinessGateConfig rgCfg = new ReadinessGateConfig(
                true,
                Collections.singletonList("Vault"),
                Collections.singletonList("ready-sig"),
                60,
                ReadinessGateConfig.ActionOnFailure.BLOCK,
                true,
                null,
                null);
        BukkitReadinessGate gate = new BukkitReadinessGate(
                null,
                Logger.getLogger("test"),
                rgCfg,
                System::currentTimeMillis,
                "Vault"::equals,
                () -> {
                    SelfStatusReporter r = reporterRef.get();
                    if (r != null) {
                        r.triggerNow();
                    }
                },
                () -> null,
                snap -> {
                });

        try (AeroIo io = new AeroIo()) {
            SelfStatusReporter reporter = new SelfStatusReporter(
                    configRef,
                    () -> "Arena",
                    () -> 0,
                    () -> 16,
                    () -> null,
                    () -> false,
                    localState,
                    gate::snapshot,
                    c -> stubClient,
                    io,
                    Logger.getLogger("test"),
                    20L);
            reporterRef.set(reporter);

            // 1. PENDING push forces localJoinable=false and joinable=false
            reporter.triggerNow();
            assertTrue(nextPush.get().await(2, TimeUnit.SECONDS));
            SelfStatusRequest req1 = pushed.get(pushed.size() - 1);
            assertEquals("PENDING", req1.getReadinessState());
            assertTrue(req1.getReadinessReason() != null && !req1.getReadinessReason().isEmpty());
            assertEquals(Boolean.FALSE, req1.getLocalJoinable());
            assertEquals(Boolean.FALSE, req1.getJoinable());

            // 2. READY push restores localJoinable=true and omits readinessReason
            nextPush.set(new CountDownLatch(1));
            gate.onPostEnableTick();
            gate.markReady("ready-sig");
            assertTrue(nextPush.get().await(2, TimeUnit.SECONDS));
            SelfStatusRequest req2 = pushed.get(pushed.size() - 1);
            assertEquals("READY", req2.getReadinessState());
            assertNull(req2.getReadinessReason());
            assertEquals(Boolean.TRUE, req2.getLocalJoinable());
            assertEquals(Boolean.TRUE, req2.getJoinable());

            // 3. FAILED push immediately forces localJoinable=false and includes failure reason
            nextPush.set(new CountDownLatch(1));
            gate.failReadiness("Arena map corrupted");
            assertTrue(nextPush.get().await(2, TimeUnit.SECONDS));
            SelfStatusRequest req3 = pushed.get(pushed.size() - 1);
            assertEquals("FAILED", req3.getReadinessState());
            assertEquals("Arena map corrupted", req3.getReadinessReason());
            assertEquals(Boolean.FALSE, req3.getLocalJoinable());
            assertEquals(Boolean.FALSE, req3.getJoinable());
        }
    }

    @Test
    void selfStatusReporterEmitsExplicitLocalJoinableJsonAcrossReadinessPluginOverrideAndDrainTransitions()
            throws Exception {
        AeroConfig cfg = new AeroConfig(
                "https://panel.example", "srv-2", "token-2", AeroConfig.ControlConfig.disabled());
        AtomicReference<AeroConfig> configRef = new AtomicReference<>(cfg);
        // No plugin override set (localState.localJoinable() == null)
        LocalServerState localState = new LocalServerState();
        java.util.concurrent.atomic.AtomicBoolean draining = new java.util.concurrent.atomic.AtomicBoolean(false);

        List<SelfStatusRequest> pushed = new CopyOnWriteArrayList<>();
        AtomicReference<CountDownLatch> nextPush = new AtomicReference<>(new CountDownLatch(1));

        PanelClient stubClient = new StubStatusClient(req -> {
            pushed.add(req);
            nextPush.get().countDown();
        });

        AtomicReference<SelfStatusReporter> reporterRef = new AtomicReference<>();
        ReadinessGateConfig rgCfg = new ReadinessGateConfig(
                true,
                Collections.singletonList("Vault"),
                Collections.singletonList("arena-ready"),
                60,
                ReadinessGateConfig.ActionOnFailure.BLOCK,
                true,
                null,
                null);
        BukkitReadinessGate gate = new BukkitReadinessGate(
                null,
                Logger.getLogger("test"),
                rgCfg,
                System::currentTimeMillis,
                "Vault"::equals,
                () -> {
                    SelfStatusReporter r = reporterRef.get();
                    if (r != null) {
                        r.triggerNow();
                    }
                },
                () -> null,
                snap -> {
                });

        try (AeroIo io = new AeroIo()) {
            SelfStatusReporter reporter = new SelfStatusReporter(
                    configRef,
                    () -> "Lobby",
                    () -> 0,
                    () -> 20,
                    () -> null,
                    draining::get,
                    localState,
                    gate::snapshot,
                    c -> stubClient,
                    io,
                    Logger.getLogger("test"),
                    20L);
            reporterRef.set(reporter);
            localState.setOnChangeListener(reporter::triggerNow);

            // 1. PENDING -> JSON contains "localJoinable":false
            reporter.triggerNow();
            assertTrue(nextPush.get().await(2, TimeUnit.SECONDS));
            SelfStatusRequest pendingReq = pushed.get(pushed.size() - 1);
            String pendingJson = AeroJson.mapper().writeValueAsString(pendingReq);
            assertEquals("PENDING", pendingReq.getReadinessState());
            assertEquals(Boolean.FALSE, pendingReq.getLocalJoinable());
            assertTrue(pendingJson.contains("\"localJoinable\":false"), pendingJson);

            // 2. PENDING -> READY with NO plugin override -> JSON explicitly contains "localJoinable":true
            nextPush.set(new CountDownLatch(1));
            gate.onPostEnableTick();
            gate.markReady("arena-ready");
            assertTrue(nextPush.get().await(2, TimeUnit.SECONDS));
            SelfStatusRequest readyReq = pushed.get(pushed.size() - 1);
            String readyJson = AeroJson.mapper().writeValueAsString(readyReq);
            assertEquals("READY", readyReq.getReadinessState());
            assertNull(localState.localJoinable());
            assertEquals(Boolean.TRUE, readyReq.getLocalJoinable());
            assertEquals(Boolean.TRUE, readyReq.getJoinable());
            assertTrue(readyJson.contains("\"localJoinable\":true"), readyJson);

            // 3. READY + plugin setLocalJoinable(false) -> JSON contains "localJoinable":false
            nextPush.set(new CountDownLatch(1));
            localState.setLocalJoinable(false);
            assertTrue(nextPush.get().await(2, TimeUnit.SECONDS));
            SelfStatusRequest overrideFalseReq = pushed.get(pushed.size() - 1);
            String overrideFalseJson = AeroJson.mapper().writeValueAsString(overrideFalseReq);
            assertEquals("READY", overrideFalseReq.getReadinessState());
            assertEquals(Boolean.FALSE, overrideFalseReq.getLocalJoinable());
            assertEquals(Boolean.FALSE, overrideFalseReq.getJoinable());
            assertTrue(overrideFalseJson.contains("\"localJoinable\":false"), overrideFalseJson);

            // 4. READY + plugin clearLocalJoinable() -> JSON explicitly contains "localJoinable":true
            nextPush.set(new CountDownLatch(1));
            localState.clearLocalJoinable();
            assertTrue(nextPush.get().await(2, TimeUnit.SECONDS));
            SelfStatusRequest clearedReq = pushed.get(pushed.size() - 1);
            String clearedJson = AeroJson.mapper().writeValueAsString(clearedReq);
            assertEquals("READY", clearedReq.getReadinessState());
            assertNull(localState.localJoinable());
            assertEquals(Boolean.TRUE, clearedReq.getLocalJoinable());
            assertEquals(Boolean.TRUE, clearedReq.getJoinable());
            assertTrue(clearedJson.contains("\"localJoinable\":true"), clearedJson);

            // 5. READY + draining -> JSON contains "localJoinable":false; drain cleared -> "localJoinable":true
            nextPush.set(new CountDownLatch(1));
            draining.set(true);
            reporter.triggerNow();
            assertTrue(nextPush.get().await(2, TimeUnit.SECONDS));
            SelfStatusRequest drainingReq = pushed.get(pushed.size() - 1);
            String drainingJson = AeroJson.mapper().writeValueAsString(drainingReq);
            assertEquals(Boolean.FALSE, drainingReq.getLocalJoinable());
            assertEquals(Boolean.FALSE, drainingReq.getJoinable());
            assertTrue(drainingJson.contains("\"localJoinable\":false"), drainingJson);

            nextPush.set(new CountDownLatch(1));
            draining.set(false);
            reporter.triggerNow();
            assertTrue(nextPush.get().await(2, TimeUnit.SECONDS));
            SelfStatusRequest afterDrainReq = pushed.get(pushed.size() - 1);
            String afterDrainJson = AeroJson.mapper().writeValueAsString(afterDrainReq);
            assertEquals(Boolean.TRUE, afterDrainReq.getLocalJoinable());
            assertEquals(Boolean.TRUE, afterDrainReq.getJoinable());
            assertTrue(afterDrainJson.contains("\"localJoinable\":true"), afterDrainJson);
        }
    }

    @Test
    void controlHealthEndpointReturns503OnPendingOrFailedAnd200OnReadyOrDisabled() throws Exception {
        OnlineRoster roster = new OnlineRoster(System::currentTimeMillis, 50);
        AtomicReference<AeroConfig> cfgRef = new AtomicReference<>(AeroConfig.empty());
        AtomicReference<ReadinessSnapshot> snapRef = new AtomicReference<>(
                new ReadinessSnapshot(
                        ReadinessState.PENDING,
                        "Waiting for readiness signals: init",
                        Collections.<String>emptySet(),
                        Collections.singleton("init")));

        try (AeroIo io = new AeroIo()) {
            BukkitFleetService fleet = new BukkitFleetService(null, cfgRef, () -> null, io);
            BukkitControlHttpServer server = new BukkitControlHttpServer(
                    null,
                    Logger.getLogger("test"),
                    cfgRef,
                    () -> fleet,
                    () -> null,
                    roster,
                    null,
                    null,
                    new LocalServerState(),
                    () -> true,
                    req -> null);
            server.setReadinessSupplier(snapRef::get);

            int port;
            try (java.net.ServerSocket ss = new java.net.ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                port = ss.getLocalPort();
            }
            server.start(new AeroConfig.ControlConfig(true, "127.0.0.1", port, "secret-token"));
            try {
                String healthUrl = "http://127.0.0.1:" + port + ControlApi.HEALTH_PATH;

                // PENDING -> 503 with ready=false
                HttpResult pending = get(healthUrl, "secret-token");
                assertEquals(503, pending.status);
                JsonNode pendingJson = AeroJson.mapper().readTree(pending.body);
                assertFalse(pendingJson.path("ready").asBoolean());
                assertEquals("PENDING", pendingJson.path("readinessState").asText());
                assertEquals("Waiting for readiness signals: init", pendingJson.path("readinessReason").asText());
                assertFalse(pendingJson.path("localJoinable").asBoolean());

                // READY -> 200 with ready=true
                snapRef.set(new ReadinessSnapshot(
                        ReadinessState.READY, "", Collections.<String>emptySet(), Collections.<String>emptySet()));
                HttpResult ready = get(healthUrl, "secret-token");
                assertEquals(200, ready.status);
                JsonNode readyJson = AeroJson.mapper().readTree(ready.body);
                assertTrue(readyJson.path("ready").asBoolean());
                assertEquals("READY", readyJson.path("readinessState").asText());
                assertTrue(readyJson.path("readinessReason").isMissingNode());

                // FAILED -> 503 with ready=false and reason
                snapRef.set(new ReadinessSnapshot(
                        ReadinessState.FAILED,
                        "Required plugin not enabled: Vault",
                        Collections.singleton("Vault"),
                        Collections.<String>emptySet()));
                HttpResult failed = get(healthUrl, "secret-token");
                assertEquals(503, failed.status);
                JsonNode failedJson = AeroJson.mapper().readTree(failed.body);
                assertFalse(failedJson.path("ready").asBoolean());
                assertEquals("FAILED", failedJson.path("readinessState").asText());
                assertEquals("Required plugin not enabled: Vault", failedJson.path("readinessReason").asText());

                // DISABLED -> 200 with ready=true
                snapRef.set(ReadinessSnapshot.disabled());
                HttpResult disabled = get(healthUrl, "secret-token");
                assertEquals(200, disabled.status);
                JsonNode disabledJson = AeroJson.mapper().readTree(disabled.body);
                assertTrue(disabledJson.path("ready").asBoolean());
                assertEquals("DISABLED", disabledJson.path("readinessState").asText());
            } finally {
                server.stop();
            }
        }
    }

    @Test
    void fleetServiceReadinessApiDelegatesThroughPublicFacadeAndEnforcesWhitelist() throws Exception {
        ReadinessGateConfig rgCfg = new ReadinessGateConfig(
                true,
                Collections.<String>emptyList(),
                Collections.singletonList("arena"),
                60,
                ReadinessGateConfig.ActionOnFailure.BLOCK,
                true,
                null,
                null);
        BukkitReadinessGate gate = new BukkitReadinessGate(
                null,
                Logger.getLogger("test"),
                rgCfg,
                System::currentTimeMillis,
                name -> true,
                () -> {
                },
                () -> null,
                snap -> {
                });
        gate.onPostEnableTick();

        AeroConfig openCfg = new AeroConfig(
                "https://panel.example", "arena-1", "tok", AeroConfig.ControlConfig.disabled());
        AtomicReference<AeroConfig> cfgRef = new AtomicReference<>(openCfg);

        try (AeroIo io = new AeroIo()) {
            BukkitFleetService fleet = new BukkitFleetService(
                    null, cfgRef, () -> null, io, new LocalServerState(), () -> gate);
            AeroFleetService facade = fleet.publicFacade();

            assertFalse(facade.isReadinessGatePassed());
            assertEquals("PENDING", facade.readinessState());

            facade.markReady("arena");
            assertTrue(facade.isReadinessGatePassed());
            assertEquals("READY", facade.readinessState());

            // Enable ENFORCE whitelist -> untrusted external callers blocked on all 4 readiness API methods
            AeroConfig enforceCfg = new AeroConfig(
                    "https://panel.example",
                    "arena-1",
                    "tok",
                    false,
                    AeroConfig.ControlConfig.disabled(),
                    new AeroConfig.ApiWhitelistConfig(
                            true,
                            AeroConfig.ApiWhitelistConfig.Mode.ENFORCE,
                            false,
                            Collections.singletonList("AllowedPlugin"),
                            Collections.<String>emptyList()));
            cfgRef.set(enforceCfg);

            ClassLoader untrusted = new ClassLoader(BukkitReadinessGateTest.class.getClassLoader()) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    if (UntrustedReadinessCaller.class.getName().equals(name)) {
                        String res = name.replace('.', '/') + ".class";
                        try (InputStream in = getParent().getResourceAsStream(res)) {
                            ByteArrayOutputStream out = new ByteArrayOutputStream();
                            byte[] buf = new byte[4096];
                            int n;
                            while ((n = in.read(buf)) != -1) {
                                out.write(buf, 0, n);
                            }
                            byte[] bytes = out.toByteArray();
                            Class<?> c = defineClass(name, bytes, 0, bytes.length);
                            if (resolve) {
                                resolveClass(c);
                            }
                            return c;
                        } catch (Exception e) {
                            throw new ClassNotFoundException(name, e);
                        }
                    }
                    return super.loadClass(name, resolve);
                }
            };
            Class<?> callerCls = untrusted.loadClass(UntrustedReadinessCaller.class.getName());
            for (String op : new String[] {"markReady", "failReadiness", "isReadinessGatePassed", "readinessState"}) {
                Runnable call = (Runnable) callerCls
                        .getConstructor(AeroFleetService.class, String.class)
                        .newInstance(facade, op);
                assertThrows(SecurityException.class, call::run, "Expected SecurityException for " + op);
            }

            // Internal / authorized call still works after disabling whitelist
            cfgRef.set(openCfg);
            facade.failReadiness("Fatal arena init error");
            assertFalse(facade.isReadinessGatePassed());
            assertEquals("FAILED", facade.readinessState());
        }
    }

    public static final class UntrustedReadinessCaller implements Runnable {
        private final AeroFleetService fleet;
        private final String op;

        public UntrustedReadinessCaller(AeroFleetService fleet, String op) {
            this.fleet = fleet;
            this.op = op;
        }

        @Override
        public void run() {
            if ("markReady".equals(op)) {
                fleet.markReady("arena");
            } else if ("failReadiness".equals(op)) {
                fleet.failReadiness("spoofed");
            } else if ("isReadinessGatePassed".equals(op)) {
                fleet.isReadinessGatePassed();
            } else if ("readinessState".equals(op)) {
                fleet.readinessState();
            }
        }
    }

    @Test
    void keepsPlayersOutWhenARequiredModuleIsMissing(@TempDir Path folder) throws Exception {
        Files.write(folder.resolve("modules.json"), ("{\"schema\": 1, \"modules\": [{\"id\": \"party\", "
                + "\"version\": \"1.0.0\", \"file\": \"party-1.0.0.jar\", \"sha256\": \""
                + String.join("", Collections.nCopies(64, "0"))
                + "\", \"required\": true}]}").getBytes(StandardCharsets.UTF_8));
        ModuleManager modules = new ModuleManager(folder, Collections.emptyList(), new BukkitModulePlatform(null, () -> "") {
            @Override
            public boolean isPluginInstalled(String name) {
                return false;
            }

            @Override
            public void write(Level level, String message, Throwable error) {
                // The missing module is what this test wants.
            }
        });
        AeroConfig config = new AeroConfig("", "", "", AeroConfig.ControlConfig.disabled());
        assertFalse(config.readinessGate().enabled());

        BukkitReadinessGate gate = new BukkitReadinessGate(
                null, new AtomicReference<>(config), () -> { }, () -> null, modules);
        assertEquals(ReadinessState.PENDING, gate.state());
        modules.start(null);
        gate.onPostEnableTick();

        assertFalse(modules.provides("module:party"));
        AsyncPlayerPreLoginEvent login = new AsyncPlayerPreLoginEvent(
                "Steve", InetAddress.getByName("127.0.0.1"), UUID.randomUUID());
        gate.onAsyncPlayerPreLogin(login);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, login.getLoginResult());
    }

    @Test
    void staysOffWithoutAModuleList(@TempDir Path folder) {
        ModuleManager modules = new ModuleManager(folder, Collections.emptyList(), new BukkitModulePlatform(null, () -> ""));
        AeroConfig config = new AeroConfig("", "", "", AeroConfig.ControlConfig.disabled());
        BukkitReadinessGate gate = new BukkitReadinessGate(
                null, new AtomicReference<>(config), () -> { }, () -> null, modules);
        assertFalse(gate.isEnabled());
    }

    private static Player stubPlayer(String name) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    if ("getName".equals(method.getName())) {
                        return name;
                    }
                    if ("isOnline".equals(method.getName())) {
                        return Boolean.TRUE;
                    }
                    return null;
                });
    }

    private static Plugin stubPlugin(String name) {
        return (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, method, args) -> {
                    if ("getName".equals(method.getName())) {
                        return name;
                    }
                    if ("isEnabled".equals(method.getName())) {
                        return Boolean.FALSE;
                    }
                    return null;
                });
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static HttpResult get(String url, String token) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        conn.setRequestProperty(ControlApi.TOKEN_HEADER, token);
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String respBody = "";
        if (in != null) {
            try (InputStream stream = in) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[1024];
                int n;
                while ((n = stream.read(chunk)) != -1) {
                    buf.write(chunk, 0, n);
                }
                respBody = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        conn.disconnect();
        return new HttpResult(status, respBody);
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
