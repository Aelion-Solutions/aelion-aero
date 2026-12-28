package com.aelion.aero.bungee;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.BackendEntry;
import com.aelion.aero.common.control.BackendRegistry;
import com.aelion.aero.common.control.ProxyBackendRole;
import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.fleet.LocalServerState;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.event.ServerKickEvent;
import org.junit.jupiter.api.Test;

class BungeeShutdownMessagesTest {

    @Test
    void vanillaKickRedirectsWithRescuedChatOrUsesNoLobbyAndPreservesCustomKicks() {
        ServerInfo arena = stubServerInfo("arena-1");
        ServerInfo lobby = stubServerInfo("lobby-1");
        Map<String, ServerInfo> map = new HashMap<>();
        map.put("arena-1", arena);
        map.put("lobby-1", lobby);
        ProxyServer proxy = stubProxy(map, Collections.emptyList());

        BackendRegistryService registry = new BackendRegistryService(proxy, Logger.getLogger("test"));
        BackendEntry lobbyEntry = new BackendEntry("lobby-1", "127.0.0.1:25566", ProxyBackendRole.LOBBY);
        lobbyEntry.setJoinable(true);
        registry.apply(new BackendRegistry(Collections.singletonList(lobbyEntry)));

        BackendPlayerRouter router = new BackendPlayerRouter(
                registry, null, null, new PlayerTransfers(registry, new SlotReservations(), () -> null), AeroConfig::empty, Logger.getLogger("test"));

        AtomicReference<String> sentChat = new AtomicReference<>();
        ProxiedPlayer player = stubPlayer("Alex", sentChat, null);

        // Vanilla "Server closed" with healthy fallback -> redirected + rescued chat
        ServerKickEvent rescuedEvent = new ServerKickEvent(
                player,
                arena,
                new BaseComponent[] {new TextComponent("Server closed")},
                null,
                ServerKickEvent.State.CONNECTED);
        router.onServerKick(rescuedEvent);
        assertTrue(rescuedEvent.isCancelled());
        assertEquals("lobby-1", rescuedEvent.getCancelServer().getName());
        assertNotNull(sentChat.get());
        assertTrue(sentChat.get().contains("arena-1"));
        assertTrue(sentChat.get().contains("lobby-1"));

        // No fallback lobby -> vanilla "Server closed" replaced with backend-no-lobby
        BackendRegistryService emptyRegistry = new BackendRegistryService(
                stubProxy(Collections.emptyMap(), Collections.emptyList()), Logger.getLogger("test"));
        BackendPlayerRouter noLobbyRouter = new BackendPlayerRouter(
                emptyRegistry, null, null, new PlayerTransfers(emptyRegistry, new SlotReservations(), () -> null), AeroConfig::empty, Logger.getLogger("test"));

        ServerKickEvent noLobbyEvent = new ServerKickEvent(
                player,
                arena,
                new BaseComponent[] {new TextComponent("Server closed")},
                null,
                ServerKickEvent.State.CONNECTED);
        noLobbyRouter.onServerKick(noLobbyEvent);
        assertFalse(noLobbyEvent.isCancelled());
        String noLobbyPlain = BaseComponent.toPlainText(noLobbyEvent.getKickReasonComponent());
        assertTrue(noLobbyPlain.contains("Server Restarting"));
        assertTrue(noLobbyPlain.contains("arena-1"));

        // Custom server kick -> 100% preserved untouched
        ServerKickEvent customKick = new ServerKickEvent(
                player,
                arena,
                new BaseComponent[] {new TextComponent("Kicked for griefing")},
                null,
                ServerKickEvent.State.CONNECTED);
        noLobbyRouter.onServerKick(customKick);
        assertFalse(customKick.isCancelled());
        assertEquals("Kicked for griefing", BaseComponent.toPlainText(customKick.getKickReasonComponent()));
    }

    @Test
    void bungeeShutdownDisconnectsConnectedPlayersAndFleetUpdateGameStateEnforcesWhitelist() throws Exception {
        AtomicReference<String> disconnected = new AtomicReference<>();
        ProxiedPlayer player = stubPlayer("Alex", null, disconnected);
        ProxyServer proxy = stubProxy(Collections.emptyMap(), Collections.singletonList(player));

        BungeeShutdownMessages.disconnectAllForShutdown(proxy, AeroConfig.empty());
        assertNotNull(disconnected.get());
        assertTrue(disconnected.get().contains("Network Restarting"));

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
        BungeeFleetService fleet = new BungeeFleetService(
                null,
                Logger.getLogger("test"),
                () -> enforceCfg,
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                () -> null,
                new LocalServerState(),
                null);

        ClassLoader untrusted = new ClassLoader(BungeeShutdownMessagesTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (UntrustedBungeeGameStateCaller.class.getName().equals(name)) {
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
        Class<?> callerCls = untrusted.loadClass(UntrustedBungeeGameStateCaller.class.getName());
        Runnable call = (Runnable) callerCls.getConstructor(AeroFleetService.class).newInstance(fleet);
        assertThrows(SecurityException.class, call::run);
    }

    public static final class UntrustedBungeeGameStateCaller implements Runnable {
        private final AeroFleetService fleet;

        public UntrustedBungeeGameStateCaller(AeroFleetService fleet) {
            this.fleet = fleet;
        }

        @Override
        public void run() {
            fleet.updateGameState("INGAME", false, "bw", "MapA");
        }
    }

    private static ServerInfo stubServerInfo(String name) {
        InetSocketAddress addr = new InetSocketAddress("127.0.0.1", 25566);
        return (ServerInfo) Proxy.newProxyInstance(
                ServerInfo.class.getClassLoader(),
                new Class<?>[] {ServerInfo.class},
                (proxy, method, args) -> {
                    if ("getName".equals(method.getName())) {
                        return name;
                    }
                    if ("getPlayers".equals(method.getName())) {
                        return Collections.emptyList();
                    }
                    if ("getSocketAddress".equals(method.getName()) || "getAddress".equals(method.getName())) {
                        return addr;
                    }
                    return null;
                });
    }

    private static ProxyServer stubProxy(Map<String, ServerInfo> servers, List<ProxiedPlayer> players) {
        return new StubProxyServer(servers, players);
    }

    private static ProxiedPlayer stubPlayer(
            String name,
            AtomicReference<String> chatCapture,
            AtomicReference<String> disconnectCapture
    ) {
        return (ProxiedPlayer) Proxy.newProxyInstance(
                ProxiedPlayer.class.getClassLoader(),
                new Class<?>[] {ProxiedPlayer.class},
                (proxy, method, args) -> {
                    if ("getName".equals(method.getName())) {
                        return name;
                    }
                    if ("sendMessage".equals(method.getName()) && chatCapture != null && args != null && args.length > 0) {
                        if (args[0] instanceof BaseComponent) {
                            chatCapture.set(BaseComponent.toPlainText((BaseComponent) args[0]));
                        } else if (args[0] instanceof BaseComponent[]) {
                            chatCapture.set(BaseComponent.toPlainText((BaseComponent[]) args[0]));
                        }
                        return null;
                    }
                    if ("disconnect".equals(method.getName()) && disconnectCapture != null && args != null && args.length > 0) {
                        if (args[0] instanceof BaseComponent) {
                            disconnectCapture.set(BaseComponent.toPlainText((BaseComponent) args[0]));
                        } else if (args[0] instanceof BaseComponent[]) {
                            disconnectCapture.set(BaseComponent.toPlainText((BaseComponent[]) args[0]));
                        }
                        return null;
                    }
                    return null;
                });
    }
}
