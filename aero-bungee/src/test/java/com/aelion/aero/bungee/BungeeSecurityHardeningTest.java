package com.aelion.aero.bungee;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.fleet.LocalServerState;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.UUID;
import java.util.logging.Logger;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.event.ServerConnectEvent;
import org.junit.jupiter.api.Test;

class BungeeSecurityHardeningTest {

    @Test
    void pluginDoesNotExposePublicConfigOrPanelClient() throws Exception {
        Method aeroConfigMethod = AeroBungeePlugin.class.getDeclaredMethod("aeroConfig");
        assertFalse(Modifier.isPublic(aeroConfigMethod.getModifiers()),
                "aeroConfig() must not be public on AeroBungeePlugin");
        Method panelClientMethod = AeroBungeePlugin.class.getDeclaredMethod("panelClient");
        assertFalse(Modifier.isPublic(panelClientMethod.getModifiers()),
                "panelClient() must not be public on AeroBungeePlugin");
    }

    @Test
    void serverConnectBlocksMidSessionSwitchIntoDrainingBackend() {
        BackendRegistryService registry = new BackendRegistryService(null, Logger.getLogger("test"));
        registry.setBackendDraining("maint-1", true);

        BackendPlayerRouter router = new BackendPlayerRouter(
                registry, null, null, Logger.getLogger("test"));

        ServerInfo maint = stubServerInfo("maint-1");

        ProxiedPlayer regular = stubPlayer("Steve", false);
        ServerConnectEvent blocked = new ServerConnectEvent(regular, maint, ServerConnectEvent.Reason.COMMAND);
        router.onServerConnect(blocked);
        assertTrue(blocked.isCancelled(), "Mid-session switch to draining backend must be cancelled");

        ProxiedPlayer staff = stubPlayer("Admin", true);
        ServerConnectEvent allowed = new ServerConnectEvent(staff, maint, ServerConnectEvent.Reason.COMMAND);
        router.onServerConnect(allowed);
        assertFalse(allowed.isCancelled(), "Staff with maintenance bypass must be allowed");
    }

    @Test
    void bungeeDrainEnforcementRunsAtHighestPriorityAndBlocksNormalPluginOverrides() throws Exception {
        net.md_5.bungee.event.EventHandler loginHandler = BackendPlayerRouter.class
                .getDeclaredMethod("onLogin", net.md_5.bungee.api.event.LoginEvent.class)
                .getAnnotation(net.md_5.bungee.event.EventHandler.class);
        net.md_5.bungee.event.EventHandler enforceHandler = BackendPlayerRouter.class
                .getDeclaredMethod("onServerConnectEnforceDrain", ServerConnectEvent.class)
                .getAnnotation(net.md_5.bungee.event.EventHandler.class);
        assertTrue(loginHandler.priority() == net.md_5.bungee.event.EventPriority.HIGHEST,
                "onLogin must run at EventPriority.HIGHEST");
        assertTrue(enforceHandler.priority() == net.md_5.bungee.event.EventPriority.HIGHEST,
                "onServerConnectEnforceDrain must run at EventPriority.HIGHEST");

        BackendRegistryService registry = new BackendRegistryService(null, Logger.getLogger("test"));
        registry.setBackendDraining("game-1", true);
        BackendPlayerRouter router = new BackendPlayerRouter(
                registry, null, null, Logger.getLogger("test"));

        ServerInfo lobby = stubServerInfo("lobby-1");
        ServerInfo drainingGame = stubServerInfo("game-1");
        ProxiedPlayer regular = stubPlayer("Steve", false);

        // Simulate LOW routing to healthy lobby -> NORMAL plugin redirecting to draining game-1
        ServerConnectEvent event = new ServerConnectEvent(regular, lobby, ServerConnectEvent.Reason.COMMAND);
        router.onServerConnect(event);
        assertFalse(event.isCancelled());
        event.setTarget(drainingGame);

        // Aero HIGHEST enforcement blocks the NORMAL-plugin redirect
        router.onServerConnectEnforceDrain(event);
        assertTrue(event.isCancelled(),
                "HIGHEST-priority enforcement must block NORMAL-plugin redirect to draining backend");
    }

    @Test
    void fromLegacyVisualOnlyStripsAutoLinkifiedOpenUrlEvents() {
        net.md_5.bungee.api.chat.BaseComponent comp =
                BungeeBroadcastDispatcher.fromLegacyVisualOnly("§eVisit https://phish.example now!");
        assertNoInteractiveBungeeEvents(comp);
        assertTrue(comp.toPlainText().contains("https://phish.example"));
    }

    private static void assertNoInteractiveBungeeEvents(net.md_5.bungee.api.chat.BaseComponent comp) {
        assertTrue(comp.getClickEvent() == null, "Auto-linkified ClickEvent must be stripped");
        assertTrue(comp.getHoverEvent() == null, "HoverEvent must be stripped");
        assertTrue(comp.getInsertion() == null, "Insertion must be stripped");
        if (comp.getExtra() != null) {
            for (net.md_5.bungee.api.chat.BaseComponent child : comp.getExtra()) {
                assertNoInteractiveBungeeEvents(child);
            }
        }
    }

    @Test
    void bungeeFleetServiceEnforcesWhitelistGuard() throws Exception {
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

        ClassLoader untrusted = new ClassLoader(BungeeSecurityHardeningTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (UntrustedBungeeCaller.class.getName().equals(name)) {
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
        Class<?> callerCls = untrusted.loadClass(UntrustedBungeeCaller.class.getName());
        Runnable call = (Runnable) callerCls.getConstructor(AeroFleetService.class).newInstance(fleet);
        assertThrows(SecurityException.class, call::run);
    }

    public static final class UntrustedBungeeCaller implements Runnable {
        private final AeroFleetService fleet;

        public UntrustedBungeeCaller(AeroFleetService fleet) {
            this.fleet = fleet;
        }

        @Override
        public void run() {
            fleet.kickPlayer(UUID.randomUUID(), "bye");
        }
    }

    private static ServerInfo stubServerInfo(String name) {
        return (ServerInfo) Proxy.newProxyInstance(
                ServerInfo.class.getClassLoader(),
                new Class<?>[] {ServerInfo.class},
                (proxy, method, args) -> "getName".equals(method.getName()) ? name : null);
    }

    private static ProxiedPlayer stubPlayer(String name, boolean bypass) {
        return (ProxiedPlayer) Proxy.newProxyInstance(
                ProxiedPlayer.class.getClassLoader(),
                new Class<?>[] {ProxiedPlayer.class},
                (proxy, method, args) -> {
                    if ("getName".equals(method.getName())) {
                        return name;
                    }
                    if ("hasPermission".equals(method.getName())) {
                        return bypass && Permissions.MAINTENANCE_BYPASS.equals(args[0]);
                    }
                    return null;
                });
    }
}
