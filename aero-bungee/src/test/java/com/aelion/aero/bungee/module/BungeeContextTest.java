package com.aelion.aero.bungee.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.bungee.StubProxyServer;
import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.module.ModuleManager;
import com.aelion.aero.module.ModuleText;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.ServerConnectEvent;
import net.md_5.bungee.api.plugin.Command;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.api.plugin.PluginDescription;
import net.md_5.bungee.api.plugin.PluginManager;
import net.md_5.bungee.api.plugin.TabExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BungeeContextTest {

    private final SlotReservations reservations = new SlotReservations();
    private final List<BaseComponent[]> received = new ArrayList<>();
    private final Set<String> permissions = new HashSet<>();
    private final ProxiedPlayer player = stubPlayer();
    private PluginManager plugins;
    private ModuleManager modules;

    @TempDir
    Path folder;

    @BeforeEach
    void startDemoModule() throws Exception {
        Path aero = folder.resolve("AelionAero");
        Path jar = Files.createDirectories(aero.resolve("modules")).resolve("demo-1.0.0.jar");
        try (OutputStream out = Files.newOutputStream(jar);
                ZipOutputStream zip = new ZipOutputStream(out);
                InputStream code = getClass().getResourceAsStream("/demo/DemoModule.class")) {
            zip.putNextEntry(new ZipEntry("aero-module.json"));
            zip.write(("{\"id\": \"demo\", \"version\": \"1.0.0\", \"moduleApi\": 1, "
                    + "\"main\": {\"bungee\": \"demo.DemoModule\"}}").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("demo/DemoModule.class"));
            zip.write(code.readAllBytes());
            zip.closeEntry();
        }
        CommandSender console = stub(CommandSender.class, (p, method, args) -> null);
        ProxyServer proxy = new StubProxyServer(Collections.emptyMap(), List.of()) {
            @Override
            public PluginManager getPluginManager() {
                return plugins;
            }

            @Override
            public CommandSender getConsole() {
                return console;
            }

            @Override
            public File getPluginsFolder() {
                return folder.toFile();
            }
        };
        plugins = new PluginManager(proxy);
        plugins.registerCommand(null, new Command("glist") {
            @Override
            public void execute(CommandSender sender, String[] args) {
                // Only its name matters.
            }
        });
        Plugin plugin = new Plugin(proxy, new PluginDescription()) {
            @Override
            public ProxyServer getProxy() {
                return proxy;
            }

            @Override
            public Logger getLogger() {
                return proxy.getLogger();
            }
        };
        modules = new ModuleManager(aero, List.of("demo"), new BungeeModulePlatform(plugin, reservations, () -> ""));
        modules.start(null);
        assertNull(modules.report().modules().get(0).getReason());
        assertEquals("loaded", modules.report().modules().get(0).getState());
    }

    @Test
    void aModuleCanStopASwitchThatAeroDidNotStart() {
        assertTrue(switchTo("locked", ServerConnectEvent.Reason.COMMAND).isCancelled());
        assertFalse(switchTo("open", ServerConnectEvent.Reason.COMMAND).isCancelled());

        reservations.reserve(player.getUniqueId(), "locked");
        assertFalse(switchTo("locked", ServerConnectEvent.Reason.PLUGIN).isCancelled());
    }

    @Test
    void aModuleCannotStopTheRescueFromAServerThatIsGone() {
        assertFalse(switchTo("locked", ServerConnectEvent.Reason.SERVER_DOWN_REDIRECT).isCancelled());
        assertFalse(switchTo("locked", ServerConnectEvent.Reason.KICK_REDIRECT).isCancelled());
    }

    @Test
    void aFailingHandlerDoesNotStopTheSwitch() {
        assertFalse(switchTo("broken", ServerConnectEvent.Reason.COMMAND).isCancelled());
    }

    @Test
    void commandsCheckPermissionsAndKeepOtherCommands() {
        Command demo = command("demo");
        assertEquals(demo, command("d"));
        assertEquals("glist", command("glist").getName());

        assertFalse(demo.hasPermission(player));
        permissions.add("demo.use");
        assertTrue(demo.hasPermission(player));
        assertEquals(List.of("two"), ((TabExecutor) demo).onTabComplete(player, new String[] {"t"}));
        demo.execute(player, new String[0]);
        assertEquals("Hello Anna", BaseComponent.toPlainText(received.get(0)));
    }

    @Test
    void stoppingRemovesEverything() {
        modules.stop();
        assertNull(command("demo"));
        assertNull(command("d"));
        assertFalse(switchTo("locked", ServerConnectEvent.Reason.COMMAND).isCancelled());
    }

    @Test
    void clicksEndWhereTheirPartEnds() {
        BaseComponent[] components = BungeeSender.components(
                ModuleText.of("§aJoin").runCommand("/party accept").append(" or not"));
        assertEquals(2, components.length);
        assertEquals(ClickEvent.Action.RUN_COMMAND, components[0].getClickEvent().getAction());
        assertEquals("/party accept", components[0].getClickEvent().getValue());
        assertNull(components[1].getClickEvent());
    }

    private ServerConnectEvent switchTo(String server, ServerConnectEvent.Reason reason) {
        return plugins.callEvent(new ServerConnectEvent(player, stubServer(server), reason));
    }

    private Command command(String name) {
        for (Map.Entry<String, Command> entry : plugins.getCommands()) {
            if (entry.getKey().equals(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static ServerInfo stubServer(String name) {
        return stub(ServerInfo.class, (p, method, args) -> "getName".equals(method.getName()) ? name : null);
    }

    private ProxiedPlayer stubPlayer() {
        UUID id = UUID.randomUUID();
        Server lobby = stub(Server.class,
                (p, method, args) -> "getInfo".equals(method.getName()) ? stubServer("lobby") : null);
        return stub(ProxiedPlayer.class, (p, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> id;
            case "getName" -> "Anna";
            case "getServer" -> lobby;
            case "hasPermission" -> permissions.contains(args[0]);
            case "sendMessage" -> {
                received.add((BaseComponent[]) args[0]);
                yield null;
            }
            default -> null;
        });
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
