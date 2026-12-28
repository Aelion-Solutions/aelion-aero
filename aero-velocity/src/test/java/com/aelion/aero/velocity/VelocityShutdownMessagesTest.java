package com.aelion.aero.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.BackendEntry;
import com.aelion.aero.common.control.BackendRegistry;
import com.aelion.aero.common.control.ProxyBackendRole;
import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.fleet.LocalServerState;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class VelocityShutdownMessagesTest {

    @Test
    void vanillaBackendShutdownRedirectsWithRescuedChatAndEscapesServerName() {
        String evilServerName = "arena-<click:run_command:/op evil>";
        RegisteredServer evilBackend = stubServer(evilServerName);
        RegisteredServer lobby = stubServer("lobby-1");
        ProxyServer proxy = stubProxy(Map.of(evilServerName, evilBackend, "lobby-1", lobby), Collections.emptyList());

        BackendRegistryService registry = new BackendRegistryService(proxy, LoggerFactory.getLogger("test"));
        BackendEntry lobbyEntry = new BackendEntry("lobby-1", "127.0.0.1:25566", ProxyBackendRole.LOBBY);
        lobbyEntry.setJoinable(true);
        registry.apply(new BackendRegistry(Collections.singletonList(lobbyEntry)));

        BackendPlayerRouter router = new BackendPlayerRouter(
                registry, null, null, new SlotReservations(), AeroConfig::empty, LoggerFactory.getLogger("test"));

        Player player = stubPlayer(UUID.randomUUID(), "Alex", null);
        KickedFromServerEvent event = new KickedFromServerEvent(
                player,
                evilBackend,
                Component.text("Server closed"),
                false,
                KickedFromServerEvent.DisconnectPlayer.create(Component.text("Server closed")));
        router.onKickedFromServer(event);

        assertInstanceOf(KickedFromServerEvent.RedirectPlayer.class, event.getResult());
        KickedFromServerEvent.RedirectPlayer redirect = (KickedFromServerEvent.RedirectPlayer) event.getResult();
        assertEquals("lobby-1", redirect.getServer().getServerInfo().getName());
        assertNotNull(redirect.getMessageComponent());
        assertNoInteractiveStyle(redirect.getMessageComponent());
        String plain = PlainTextComponentSerializer.plainText().serialize(redirect.getMessageComponent());
        assertTrue(plain.contains(evilServerName));
        assertTrue(plain.contains("lobby-1"));
    }

    @Test
    void vanillaBackendShutdownWithNoFallbackUsesBackendNoLobbyAndCustomKickIsPreserved() {
        RegisteredServer arena = stubServer("arena-1");
        ProxyServer proxy = stubProxy(Map.of("arena-1", arena), Collections.emptyList());
        BackendRegistryService registry = new BackendRegistryService(proxy, LoggerFactory.getLogger("test"));

        BackendPlayerRouter router = new BackendPlayerRouter(
                registry, null, null, new SlotReservations(), AeroConfig::empty, LoggerFactory.getLogger("test"));

        Player player = stubPlayer(UUID.randomUUID(), "Alex", null);

        // Vanilla "Server is restarting" with NO fallback lobby -> backend-no-lobby screen
        KickedFromServerEvent vanillaKick = new KickedFromServerEvent(
                player,
                arena,
                Component.text("Server is restarting"),
                false,
                KickedFromServerEvent.DisconnectPlayer.create(Component.text("Server is restarting")));
        router.onKickedFromServer(vanillaKick);

        assertInstanceOf(KickedFromServerEvent.DisconnectPlayer.class, vanillaKick.getResult());
        Component disconnectComp =
                ((KickedFromServerEvent.DisconnectPlayer) vanillaKick.getResult()).getReasonComponent();
        assertNoInteractiveStyle(disconnectComp);
        String plain = PlainTextComponentSerializer.plainText().serialize(disconnectComp);
        assertTrue(plain.contains("Server Restarting"));
        assertTrue(plain.contains("arena-1"));

        // Custom server kick -> 100% preserved untouched
        Component customReason = Component.text("Banned by AntiCheat");
        KickedFromServerEvent customKick = new KickedFromServerEvent(
                player,
                arena,
                customReason,
                false,
                KickedFromServerEvent.DisconnectPlayer.create(customReason));
        router.onKickedFromServer(customKick);
        assertInstanceOf(KickedFromServerEvent.DisconnectPlayer.class, customKick.getResult());
        assertEquals(
                "Banned by AntiCheat",
                PlainTextComponentSerializer.plainText().serialize(
                        ((KickedFromServerEvent.DisconnectPlayer) customKick.getResult()).getReasonComponent()));
    }

    @Test
    void proxyShutdownDisconnectsConnectedPlayersWithSafeComponent() {
        AtomicReference<Component> disconnectedWith = new AtomicReference<>();
        Player player = stubPlayer(UUID.randomUUID(), "Alex", disconnectedWith);
        ProxyServer proxy = stubProxy(Collections.emptyMap(), Collections.singletonList(player));

        VelocityShutdownMessages.disconnectAllForShutdown(proxy, AeroConfig.empty());
        assertNotNull(disconnectedWith.get());
        assertNoInteractiveStyle(disconnectedWith.get());
        String plain = PlainTextComponentSerializer.plainText().serialize(disconnectedWith.get());
        assertTrue(plain.contains("Network Restarting"));
    }

    @Test
    void trailingBackslashBeforePlaceholderRendersLiteralTextWithoutStylingAndDeepNestingIsSafe() {
        String mini = com.aelion.aero.common.control.ShutdownMessageFormatter.formatMiniMessage(
                "Err \\<reason>", "s1", "l1", "<red><obfuscated>SPOOF", "Net");
        Component comp = VelocityBroadcastDispatcher.deserializeSafeMiniMessage(mini);
        String plain = PlainTextComponentSerializer.plainText().serialize(comp);
        assertTrue(plain.contains("<red><obfuscated>SPOOF"),
                "Untrusted tags after trailing backslash must render as literal text, got: " + plain);
        assertNoColorOrObfuscation(comp);

        // 250 deeply nested gradient tags must parse quickly without StackOverflowError
        StringBuilder nested = new StringBuilder();
        for (int i = 0; i < 250; i++) {
            nested.append("<gradient:red:blue>");
        }
        nested.append("Safe");
        for (int i = 0; i < 250; i++) {
            nested.append("</gradient>");
        }
        long startNs = System.nanoTime();
        Component parsed = VelocityBroadcastDispatcher.parse(nested.toString());
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertTrue(elapsedMs < 500L, "Deeply nested MiniMessage parse must complete rapidly");
        assertEquals("Safe", PlainTextComponentSerializer.plainText().serialize(parsed));
    }

    private static void assertNoColorOrObfuscation(Component component) {
        assertNull(component.color(), "Injected color tag must not be active");
        assertFalse(component.hasDecoration(net.kyori.adventure.text.format.TextDecoration.OBFUSCATED),
                "Injected obfuscated decoration must not be active");
        for (Component child : component.children()) {
            assertNoColorOrObfuscation(child);
        }
    }

    @Test
    void velocityFleetServiceUpdateGameStateEnforcesWhitelist() throws Exception {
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
                stubProxy(Collections.emptyMap(), Collections.emptyList()),
                LoggerFactory.getLogger("test"),
                () -> enforceCfg,
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                new LocalServerState(),
                null);

        ClassLoader untrusted = new ClassLoader(VelocityShutdownMessagesTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (UntrustedVelocityGameStateCaller.class.getName().equals(name)) {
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
        Class<?> callerCls = untrusted.loadClass(UntrustedVelocityGameStateCaller.class.getName());
        Runnable call = (Runnable) callerCls.getConstructor(AeroFleetService.class).newInstance(fleet);
        assertThrows(SecurityException.class, call::run);
    }

    public static final class UntrustedVelocityGameStateCaller implements Runnable {
        private final AeroFleetService fleet;

        public UntrustedVelocityGameStateCaller(AeroFleetService fleet) {
            this.fleet = fleet;
        }

        @Override
        public void run() {
            fleet.updateGameState("INGAME", false, "bw", "MapA");
        }
    }

    private static void assertNoInteractiveStyle(Component component) {
        assertNull(component.clickEvent(), "ClickEvent must never be emitted");
        assertNull(component.hoverEvent(), "HoverEvent must never be emitted");
        assertNull(component.insertion(), "Insertion must never be emitted");
        for (Component child : component.children()) {
            assertNoInteractiveStyle(child);
        }
    }

    private static ProxyServer stubProxy(Map<String, RegisteredServer> initialServers, java.util.List<Player> players) {
        Map<String, RegisteredServer> servers = new HashMap<>(initialServers);
        return (ProxyServer) Proxy.newProxyInstance(
                ProxyServer.class.getClassLoader(),
                new Class<?>[] {ProxyServer.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getPluginManager":
                            return null;
                        case "getAllServers":
                            return servers.values();
                        case "getServer":
                            return Optional.ofNullable(servers.get((String) args[0]));
                        case "registerServer": {
                            ServerInfo info = (ServerInfo) args[0];
                            RegisteredServer rs = servers.computeIfAbsent(info.getName(),
                                    n -> stubServer(n));
                            return rs;
                        }
                        case "getAllPlayers":
                            return players;
                        case "getPlayer":
                            return Optional.empty();
                        default:
                            return null;
                    }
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

    private static Player stubPlayer(UUID uuid, String username, AtomicReference<Component> disconnectCapture) {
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
                    if ("disconnect".equals(method.getName()) && disconnectCapture != null) {
                        disconnectCapture.set((Component) args[0]);
                        return null;
                    }
                    return null;
                });
    }
}
