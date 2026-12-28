package com.aelion.aero.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.fleet.LocalServerState;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class VelocitySecurityHardeningTest {

    @Test
    void broadcastParserStripsInteractiveMiniMessageTags() {
        Component comp = VelocityBroadcastDispatcher.parse(
                "<click:run_command:/op evil><hover:show_text:'<red>click'><gold><bold>Alert</bold></hover></click>"
                        + " <click:open_url:'https://phish.example'>Link</click>");
        assertNoInteractiveStyle(comp);
        String plain = PlainTextComponentSerializer.plainText().serialize(comp);
        assertEquals("Alert Link", plain);
    }

    private static void assertNoInteractiveStyle(Component component) {
        assertNull(component.clickEvent(), "ClickEvent must never be emitted by broadcast parser");
        assertNull(component.hoverEvent(), "HoverEvent must never be emitted by broadcast parser");
        assertNull(component.insertion(), "Insertion must never be emitted by broadcast parser");
        for (Component child : component.children()) {
            assertNoInteractiveStyle(child);
        }
    }

    @Test
    void serverPreConnectBlocksDrainingBackendUnlessBypassPermissionPresent() {
        ProxyServer proxy = stubProxy();
        BackendRegistryService registry = new BackendRegistryService(proxy, LoggerFactory.getLogger("test"));
        registry.setBackendDraining("maint-1", true);

        BackendPlayerRouter router = new BackendPlayerRouter(
                registry, null, null, LoggerFactory.getLogger("test"));

        RegisteredServer maintServer = stubServer("maint-1");
        RegisteredServer lobbyServer = stubServer("lobby-1");

        // Regular player attempting mid-session switch into draining/maintenance backend is DENIED.
        Player regularPlayer = stubPlayer(UUID.randomUUID(), "Steve", false);
        ServerPreConnectEvent blocked = new ServerPreConnectEvent(regularPlayer, maintServer, lobbyServer);
        router.onServerPreConnect(blocked);
        assertFalse(blocked.getResult().isAllowed(), "Mid-session switch to draining backend must be denied");

        // Staff with aelion.aero.maintenance.bypass is ALLOWED.
        Player staffPlayer = stubPlayer(UUID.randomUUID(), "Admin", true);
        ServerPreConnectEvent allowed = new ServerPreConnectEvent(staffPlayer, maintServer, lobbyServer);
        router.onServerPreConnect(allowed);
        assertTrue(allowed.getResult().isAllowed(), "Staff with maintenance bypass must be allowed");
    }

    @Test
    void drainEnforcementRunsAtLastPrioritySoNormalRoutingPluginsCannotBypassIt() throws Exception {
        com.velocitypowered.api.event.Subscribe loginSub = BackendPlayerRouter.class
                .getDeclaredMethod("onLogin", com.velocitypowered.api.event.connection.LoginEvent.class)
                .getAnnotation(com.velocitypowered.api.event.Subscribe.class);
        com.velocitypowered.api.event.Subscribe preConnectSub = BackendPlayerRouter.class
                .getDeclaredMethod("onServerPreConnect", ServerPreConnectEvent.class)
                .getAnnotation(com.velocitypowered.api.event.Subscribe.class);
        assertEquals(BackendPlayerRouter.LAST_PRIORITY, loginSub.priority(),
                "onLogin must run at PostOrder.LAST (-32768) so NORMAL/LATE plugins cannot override proxy drain");
        assertEquals(BackendPlayerRouter.LAST_PRIORITY, preConnectSub.priority(),
                "onServerPreConnect must run at PostOrder.LAST (-32768) so NORMAL/LATE plugins cannot route to draining backends");

        // Simulate EARLY routing -> NORMAL plugin redirecting initial join to draining game-1 -> LAST enforcement
        ProxyServer proxy = stubProxy();
        BackendRegistryService registry = new BackendRegistryService(proxy, LoggerFactory.getLogger("test"));
        registry.setBackendDraining("game-1", true);
        BackendPlayerRouter router = new BackendPlayerRouter(
                registry, null, null, LoggerFactory.getLogger("test"));

        Player regularPlayer = stubPlayer(UUID.randomUUID(), "Steve", false);
        RegisteredServer lobby = stubServer("lobby-1");
        RegisteredServer drainingGame = stubServer("game-1");
        ServerPreConnectEvent event = new ServerPreConnectEvent(regularPlayer, lobby, null);
        // Simulate NORMAL-priority plugin overriding target to draining backend
        event.setResult(ServerPreConnectEvent.ServerResult.allowed(drainingGame));
        // Aero LAST-priority enforcement runs after NORMAL plugin and denies connection
        router.onServerPreConnect(event);
        assertFalse(event.getResult().isAllowed(),
                "LAST-priority enforcement must block NORMAL-plugin redirect into draining backend");
    }

    @Test
    void backendRegistryApplyDoesNotBlockOnDnsForUnresolvableHostnames() {
        java.util.Map<String, RegisteredServer> registered = new java.util.HashMap<>();
        ProxyServer proxy = (ProxyServer) Proxy.newProxyInstance(
                ProxyServer.class.getClassLoader(),
                new Class<?>[] {ProxyServer.class},
                (p, method, args) -> {
                    switch (method.getName()) {
                        case "getAllServers":
                            return registered.values();
                        case "getServer":
                            return java.util.Optional.ofNullable(registered.get((String) args[0]));
                        case "registerServer": {
                            ServerInfo info = (ServerInfo) args[0];
                            RegisteredServer rs = stubServer(info.getName());
                            registered.put(info.getName(), rs);
                            return rs;
                        }
                        case "unregisterServer": {
                            ServerInfo info = (ServerInfo) args[0];
                            registered.remove(info.getName());
                            return null;
                        }
                        default:
                            return null;
                    }
                });
        BackendRegistryService service = new BackendRegistryService(proxy, LoggerFactory.getLogger("test"));
        java.util.List<com.aelion.aero.common.control.BackendEntry> entries = new java.util.ArrayList<>();
        entries.add(new com.aelion.aero.common.control.BackendEntry(
                "lobby-ip", "127.0.0.1:25565", com.aelion.aero.common.control.ProxyBackendRole.LOBBY));
        entries.add(new com.aelion.aero.common.control.BackendEntry(
                "lobby-v6", "[::1]:25566", com.aelion.aero.common.control.ProxyBackendRole.LOBBY));
        for (int i = 0; i < 50; i++) {
            entries.add(new com.aelion.aero.common.control.BackendEntry(
                    "srv-" + i, "nonexistent-" + i + ".invalid:25565",
                    com.aelion.aero.common.control.ProxyBackendRole.BACKEND));
        }

        long startNs = System.nanoTime();
        BackendRegistryService.ApplyResult res =
                service.apply(new com.aelion.aero.common.control.BackendRegistry(entries));
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertTrue(elapsedMs < 1_000L, "apply() must not block on OS DNS, took " + elapsedMs + "ms");
        assertEquals(52, res.registered());
    }

    @Test
    void velocityFleetServiceEnforcesWhitelistAndPluginDoesNotExposePublicSecrets() throws Exception {
        // Verify AeroVelocityPlugin does NOT publicly expose aeroConfig() or panelClient().
        Method aeroConfigMethod = AeroVelocityPlugin.class.getDeclaredMethod("aeroConfig");
        assertFalse(Modifier.isPublic(aeroConfigMethod.getModifiers()),
                "aeroConfig() must not be public on AeroVelocityPlugin");
        Method panelClientMethod = AeroVelocityPlugin.class.getDeclaredMethod("panelClient");
        assertFalse(Modifier.isPublic(panelClientMethod.getModifiers()),
                "panelClient() must not be public on AeroVelocityPlugin");

        // Verify VelocityFleetService enforces ApiWhitelistGuard against external ClassLoader callers.
        AeroConfig enforceCfg = new AeroConfig(
                "https://panel.example",
                "proxy-1",
                "secret-token",
                false,
                AeroConfig.ControlConfig.disabled(),
                new AeroConfig.ApiWhitelistConfig(
                        true,
                        AeroConfig.ApiWhitelistConfig.Mode.ENFORCE,
                        false,
                        Collections.singletonList("AelionSigns"),
                        Collections.emptyList()));
        VelocityFleetService fleet = new VelocityFleetService(
                stubProxy(),
                LoggerFactory.getLogger("test"),
                () -> enforceCfg,
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                new LocalServerState(),
                null);

        ClassLoader untrusted = new ClassLoader(VelocitySecurityHardeningTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (UntrustedFleetCaller.class.getName().equals(name)) {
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
        Class<?> callerCls = untrusted.loadClass(UntrustedFleetCaller.class.getName());
        Runnable kickCall = (Runnable) callerCls.getConstructor(AeroFleetService.class, boolean.class)
                .newInstance(fleet, Boolean.TRUE);
        Runnable listenerCall = (Runnable) callerCls.getConstructor(AeroFleetService.class, boolean.class)
                .newInstance(fleet, Boolean.FALSE);
        assertThrows(SecurityException.class, kickCall::run);
        assertThrows(SecurityException.class, listenerCall::run);
    }

    public static final class UntrustedFleetCaller implements Runnable {
        private final AeroFleetService fleet;
        private final boolean kick;

        public UntrustedFleetCaller(AeroFleetService fleet, boolean kick) {
            this.fleet = fleet;
            this.kick = kick;
        }

        @Override
        public void run() {
            if (kick) {
                fleet.kickPlayer(UUID.randomUUID(), "bye");
            } else {
                fleet.addFleetListener(snap -> {});
            }
        }
    }

    private static ProxyServer stubProxy() {
        return (ProxyServer) Proxy.newProxyInstance(
                ProxyServer.class.getClassLoader(),
                new Class<?>[] {ProxyServer.class},
                (proxy, method, args) -> {
                    if ("getPluginManager".equals(method.getName())) {
                        return null;
                    }
                    if ("getAllServers".equals(method.getName())) {
                        return Collections.emptyList();
                    }
                    if ("getServer".equals(method.getName()) || "getPlayer".equals(method.getName())) {
                        return java.util.Optional.empty();
                    }
                    return null;
                });
    }

    private static RegisteredServer stubServer(String name) {
        ServerInfo info = new ServerInfo(name, new InetSocketAddress("127.0.0.1", 25565));
        return (RegisteredServer) Proxy.newProxyInstance(
                RegisteredServer.class.getClassLoader(),
                new Class<?>[] {RegisteredServer.class},
                (proxy, method, args) -> {
                    if ("getServerInfo".equals(method.getName())) {
                        return info;
                    }
                    if ("getPlayersConnected".equals(method.getName())) {
                        return Collections.emptyList();
                    }
                    return null;
                });
    }

    private static Player stubPlayer(UUID uuid, String username, boolean bypass) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    if ("getUniqueId".equals(method.getName())) {
                        return uuid;
                    }
                    if ("getUsername".equals(method.getName())) {
                        return username;
                    }
                    if ("hasPermission".equals(method.getName())) {
                        String perm = (String) args[0];
                        return bypass && Permissions.MAINTENANCE_BYPASS.equals(perm);
                    }
                    return null;
                });
    }
}
