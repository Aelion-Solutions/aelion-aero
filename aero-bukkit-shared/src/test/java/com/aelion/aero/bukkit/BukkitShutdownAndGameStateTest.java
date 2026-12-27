package com.aelion.aero.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.AeroFleetService;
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
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerKickEvent;
import org.junit.jupiter.api.Test;

class BukkitShutdownAndGameStateTest {

    @Test
    void backendKickHandlerReplacesVanillaShutdownAndPreservesCustomKicks() {
        AeroConfig cfg = new AeroConfig(
                "https://panel.example", "bedwars-1", "tok", AeroConfig.ControlConfig.disabled());
        AtomicReference<AeroConfig> configRef = new AtomicReference<>(cfg);
        AtomicBoolean draining = new AtomicBoolean(false);
        BukkitShutdownMessageHandler handler = new BukkitShutdownMessageHandler(
                null, configRef, () -> null, draining::get);

        Player player = stubPlayer("Steve");

        // Vanilla "Server closed" on STOP cause -> replaced with configured backend-no-lobby message
        PlayerKickEvent vanillaStop = new PlayerKickEvent(player, "Server closed", "");
        handler.handleKickEvent(vanillaStop, "STOP", true);
        assertTrue(vanillaStop.getReason().contains("Server Restarting"));
        assertTrue(vanillaStop.getReason().contains("bedwars-1"));
        assertFalse(vanillaStop.getReason().equals("Server closed"));

        // Empty reason during RESTART_COMMAND -> replaced
        PlayerKickEvent emptyRestart = new PlayerKickEvent(player, "", "");
        handler.handleKickEvent(emptyRestart, "RESTART_COMMAND", true);
        assertTrue(emptyRestart.getReason().contains("Server Restarting"));

        // Draining server -> uses maintenance-drain template
        draining.set(true);
        PlayerKickEvent drainKick = new PlayerKickEvent(player, "Server is restarting", "");
        handler.handleKickEvent(drainKick, "STOP", true);
        assertTrue(drainKick.getReason().contains("Scheduled Maintenance"));
        draining.set(false);

        // Custom server kicks, bans, anti-cheat, custom spigot.yml restart -> 100% preserved untouched!
        PlayerKickEvent griefKick = new PlayerKickEvent(player, "Kicked for griefing", "");
        handler.handleKickEvent(griefKick, "KICK_COMMAND", false);
        assertEquals("Kicked for griefing", griefKick.getReason());

        PlayerKickEvent antiCheatKick = new PlayerKickEvent(player, "Banned by AntiCheat", "");
        handler.handleKickEvent(antiCheatKick, "PLUGIN", false);
        assertEquals("Banned by AntiCheat", antiCheatKick.getReason());

        PlayerKickEvent customSpigotRestart = new PlayerKickEvent(
                player, "Deploying Season 4 patch - back in 60s!", "");
        handler.handleKickEvent(customSpigotRestart, "RESTART_COMMAND", true);
        assertEquals("Deploying Season 4 patch - back in 60s!", customSpigotRestart.getReason());
    }

    @Test
    void updateGameStatePropagatesIntoSelfStatusRequestAndEnforcesWhitelist() throws Exception {
        AeroConfig openCfg = new AeroConfig(
                "https://panel.example", "arena-1", "token-1", AeroConfig.ControlConfig.disabled());
        AtomicReference<AeroConfig> configRef = new AtomicReference<>(openCfg);
        LocalServerState localState = new LocalServerState();

        List<SelfStatusRequest> pushed = new CopyOnWriteArrayList<>();
        CountDownLatch firstPush = new CountDownLatch(1);
        CountDownLatch secondPush = new CountDownLatch(2);

        PanelClient stubClient = new StubStatusClient(req -> {
            pushed.add(req);
            firstPush.countDown();
            secondPush.countDown();
        });

        try (AeroIo io = new AeroIo()) {
            SelfStatusReporter reporter = new SelfStatusReporter(
                    configRef,
                    () -> "Arena #1",
                    () -> 6,
                    () -> 16,
                    () -> null,
                    () -> false,
                    localState,
                    c -> stubClient,
                    io,
                    Logger.getLogger("test"),
                    25L);
            localState.setOnChangeListener(reporter::triggerDebounced);

            BukkitFleetService fleet = new BukkitFleetService(null, configRef, () -> null, io, localState);

            // 4-arg updateGameState propagates cleanly into SelfStatusRequest
            fleet.updateGameState("ingame", false, "bedwars-4v4", "Ancient Temple");
            assertTrue(firstPush.await(1, TimeUnit.SECONDS), "expected debounced push for updateGameState");
            SelfStatusRequest req1 = pushed.get(0);
            assertEquals("INGAME", req1.getCustomState());
            assertEquals(Boolean.FALSE, req1.getLocalJoinable());
            assertEquals(Boolean.FALSE, req1.getJoinable());
            assertEquals("bedwars-4v4", req1.getGameGroup());
            assertEquals("Ancient Temple", req1.getMapName());

            // 3-arg overload clears gameGroup and updates mapName
            fleet.updateGameState("lobby", true, "Waiting Hub");
            assertTrue(secondPush.await(1, TimeUnit.SECONDS), "expected debounced push for 3-arg overload");
            SelfStatusRequest req2 = pushed.get(pushed.size() - 1);
            assertEquals("LOBBY", req2.getCustomState());
            assertEquals(Boolean.TRUE, req2.getLocalJoinable());
            assertEquals(Boolean.TRUE, req2.getJoinable());
            assertNull(req2.getGameGroup());
            assertEquals("Waiting Hub", req2.getMapName());

            // Enable ApiWhitelistGuard ENFORCE mode and verify untrusted external caller is blocked!
            AeroConfig enforceCfg = new AeroConfig(
                    "https://panel.example",
                    "arena-1",
                    "token-1",
                    false,
                    AeroConfig.ControlConfig.disabled(),
                    new AeroConfig.ApiWhitelistConfig(
                            true,
                            AeroConfig.ApiWhitelistConfig.Mode.ENFORCE,
                            false,
                            Collections.singletonList("AelionSigns"),
                            Collections.emptyList()));
            configRef.set(enforceCfg);

            ClassLoader untrusted = new ClassLoader(BukkitShutdownAndGameStateTest.class.getClassLoader()) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    if (UntrustedGameStateCaller.class.getName().equals(name)
                            || UntrustedLifecycleCaller.class.getName().equals(name)) {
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
            Class<?> callerCls = untrusted.loadClass(UntrustedGameStateCaller.class.getName());
            Runnable fourArgCall = (Runnable) callerCls
                    .getConstructor(AeroFleetService.class, boolean.class)
                    .newInstance(fleet, Boolean.TRUE);
            Runnable threeArgCall = (Runnable) callerCls
                    .getConstructor(AeroFleetService.class, boolean.class)
                    .newInstance(fleet, Boolean.FALSE);
            assertThrows(SecurityException.class, fourArgCall::run);
            assertThrows(SecurityException.class, threeArgCall::run);

            // Registered public facade must NOT expose lifecycle methods (start/stop/lastError)
            AeroFleetService facade = fleet.publicFacade();
            assertFalse(facade instanceof BukkitFleetService,
                    "Public ServicesManager facade must not expose BukkitFleetService concrete type");
            for (java.lang.reflect.Method m : facade.getClass().getMethods()) {
                assertFalse("start".equals(m.getName())
                                || "stop".equals(m.getName())
                                || "lastError".equals(m.getName())
                                || "onPluginMessageReceived".equals(m.getName()),
                        "Public AeroFleetService facade must not expose lifecycle method: " + m.getName());
            }
            // Package-private BukkitFleetService lifecycle methods must also reject untrusted callers
            assertFalse(java.lang.reflect.Modifier.isPublic(BukkitFleetService.class.getModifiers()),
                    "BukkitFleetService must be package-private");
            Class<?> lifecycleCallerCls = untrusted.loadClass(UntrustedLifecycleCaller.class.getName());
            Runnable stopCall = (Runnable) lifecycleCallerCls
                    .getConstructor(Object.class, String.class)
                    .newInstance(fleet, "stop");
            Runnable startCall = (Runnable) lifecycleCallerCls
                    .getConstructor(Object.class, String.class)
                    .newInstance(fleet, "start");
            Runnable errCall = (Runnable) lifecycleCallerCls
                    .getConstructor(Object.class, String.class)
                    .newInstance(fleet, "lastError");
            assertThrows(SecurityException.class, stopCall::run);
            assertThrows(SecurityException.class, startCall::run);
            assertThrows(SecurityException.class, errCall::run);

            // Facade still enforces ApiWhitelistGuard on AeroFleetService methods
            Runnable facadeCall = (Runnable) callerCls
                    .getConstructor(AeroFleetService.class, boolean.class)
                    .newInstance(facade, Boolean.TRUE);
            assertThrows(SecurityException.class, facadeCall::run);
        }
    }

    @Test
    void kickPlayerReasonSanitizesControlCharsAndBoundsLength() {
        StringBuilder oversized = new StringBuilder();
        for (int i = 0; i < 800; i++) {
            oversized.append('A');
        }
        String sanitized = BukkitFleetService.sanitizeKickReason("Bad\u0000\u0007\nReason " + oversized);
        assertFalse(sanitized.contains("\u0000"));
        assertFalse(sanitized.contains("\u0007"));
        assertFalse(sanitized.contains("\n"));
        assertEquals(512, sanitized.length());
    }

    public static final class UntrustedLifecycleCaller implements Runnable {
        private final Object fleet;
        private final String methodName;

        public UntrustedLifecycleCaller(Object fleet, String methodName) {
            this.fleet = fleet;
            this.methodName = methodName;
        }

        @Override
        public void run() {
            try {
                java.lang.reflect.Method m = fleet.getClass().getDeclaredMethod(methodName);
                m.setAccessible(true);
                m.invoke(fleet);
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof RuntimeException) {
                    throw (RuntimeException) e.getCause();
                }
                throw new RuntimeException(e.getCause());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    public static final class UntrustedGameStateCaller implements Runnable {
        private final AeroFleetService fleet;
        private final boolean fourArg;

        public UntrustedGameStateCaller(AeroFleetService fleet, boolean fourArg) {
            this.fleet = fleet;
            this.fourArg = fourArg;
        }

        @Override
        public void run() {
            if (fourArg) {
                fleet.updateGameState("INGAME", false, "bw", "MapA");
            } else {
                fleet.updateGameState("INGAME", false, "MapA");
            }
        }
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
