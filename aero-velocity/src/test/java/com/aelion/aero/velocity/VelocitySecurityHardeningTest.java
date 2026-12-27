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

    @Test
    void renderMessageSupportsFriendlyGroupsAndEscapesInjectedTags() {
        net.kyori.adventure.text.Component rendered = BackendPlayerRouter.renderMessage(
                "<yellow><network>: <group> (<server>) -> <target_group> (<target>) [<reason>]</yellow>",
                "solo-my5uoub5-drain",
                "lobby-my4mzlr3-1",
                "<red>fake-tag</red>",
                "ExampleNet");
        String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(rendered);
        assertEquals(
                "ExampleNet: solo (solo-my5uoub5-drain) -> lobby (lobby-my4mzlr3-1) [<red>fake-tag</red>]",
                plain);
    }

    @Test
    void onKickedFromServerSkipsWhenAnotherPluginAlreadyHandledResultOrDisabled() {
        ProxyServer proxy = stubProxy();
        BackendRegistryService registry = new BackendRegistryService(proxy, org.slf4j.LoggerFactory.getLogger("test"));
        Player player = stubPlayer(UUID.randomUUID(), "Alex", false);
        RegisteredServer from = stubServer("bedwars-4x2-my1ehzog-1");
        RegisteredServer other = stubServer("lobby-my4mzlr3-1");

        // Already redirected by another proxy router -> must NOT overwrite.
        BackendPlayerRouter router = new BackendPlayerRouter(
                registry, null, null, () -> com.aelion.aero.common.config.AeroConfig.empty(),
                org.slf4j.LoggerFactory.getLogger("test"));
        com.velocitypowered.api.event.player.KickedFromServerEvent alreadyRedirected =
                new com.velocitypowered.api.event.player.KickedFromServerEvent(
                        player,
                        from,
                        net.kyori.adventure.text.Component.text("Server closed"),
                        false,
                        com.velocitypowered.api.event.player.KickedFromServerEvent.RedirectPlayer.create(
                                other, net.kyori.adventure.text.Component.text("Custom router notice")));
        router.onKickedFromServer(alreadyRedirected);
        assertTrue(alreadyRedirected.getResult()
                instanceof com.velocitypowered.api.event.player.KickedFromServerEvent.RedirectPlayer);
        assertEquals(
                "Custom router notice",
                net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(
                        ((com.velocitypowered.api.event.player.KickedFromServerEvent.RedirectPlayer)
                                alreadyRedirected.getResult()).getMessageComponent()));

        // Custom non-vanilla backend disconnect reason -> must preserve verbatim.
        net.kyori.adventure.text.Component customBan = net.kyori.adventure.text.Component.text("Custom game notice");
        com.velocitypowered.api.event.player.KickedFromServerEvent customKick =
                new com.velocitypowered.api.event.player.KickedFromServerEvent(
                        player,
                        from,
                        customBan,
                        false,
                        com.velocitypowered.api.event.player.KickedFromServerEvent.DisconnectPlayer.create(customBan));
        router.onKickedFromServer(customKick);
        assertEquals(
                "Custom game notice",
                net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(
                        ((com.velocitypowered.api.event.player.KickedFromServerEvent.DisconnectPlayer)
                                customKick.getResult()).getReasonComponent()));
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
