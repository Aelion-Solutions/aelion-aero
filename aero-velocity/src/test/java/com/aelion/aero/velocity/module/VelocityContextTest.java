package com.aelion.aero.velocity.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.module.ModuleManager;
import com.aelion.aero.module.ModuleText;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

class VelocityContextTest {

    private final SlotReservations reservations = new SlotReservations();
    private final Map<Class<?>, EventHandler<Object>> handlers = new HashMap<>();
    private final Map<String, SimpleCommand> commands = new HashMap<>();
    private final List<Component> received = new ArrayList<>();
    private final Set<String> permissions = new HashSet<>();
    private final Player player = stubPlayer();
    private ModuleManager modules;
    private boolean serverIsGone;

    @TempDir
    Path folder;

    @BeforeEach
    void startDemoModule() throws Exception {
        Path jar = Files.createDirectories(folder.resolve("modules")).resolve("demo-1.0.0.jar");
        try (OutputStream out = Files.newOutputStream(jar);
                ZipOutputStream zip = new ZipOutputStream(out);
                InputStream code = getClass().getResourceAsStream("/demo/DemoModule.class")) {
            zip.putNextEntry(new ZipEntry("aero-module.json"));
            zip.write(("{\"id\": \"demo\", \"version\": \"1.0.0\", \"moduleApi\": 1, "
                    + "\"main\": {\"velocity\": \"demo.DemoModule\"}}").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("demo/DemoModule.class"));
            zip.write(code.readAllBytes());
            zip.closeEntry();
        }
        modules = new ModuleManager(folder, List.of("demo"), new VelocityModulePlatform(
                this, stubProxy(), LoggerFactory.getLogger("test"), reservations, () -> ""));
        modules.start(null);
        assertNull(modules.report().modules().get(0).getReason());
        assertEquals("loaded", modules.report().modules().get(0).getState());
    }

    @Test
    void aModuleCanStopASwitchThatAeroDidNotStart() throws Exception {
        assertFalse(switchTo("locked").getResult().isAllowed());
        assertTrue(switchTo("open").getResult().isAllowed());

        reservations.reserve(player.getUniqueId(), "locked");
        assertTrue(switchTo("locked").getResult().isAllowed());
    }

    @Test
    void aModuleCannotStopTheRescueFromAServerThatIsGone() throws Exception {
        serverIsGone = true;
        assertTrue(switchTo("locked").getResult().isAllowed());
    }

    @Test
    void aFailingHandlerDoesNotStopTheSwitch() throws Exception {
        assertTrue(switchTo("broken").getResult().isAllowed());
    }

    @Test
    void commandsCheckPermissionsAndKeepOtherCommands() {
        assertTrue(commands.containsKey("demo"));
        assertTrue(commands.containsKey("d"));
        assertFalse(commands.containsKey("taken"));

        SimpleCommand demo = commands.get("demo");
        assertFalse(demo.hasPermission(invocation()));
        assertTrue(demo.suggest(invocation("t")).isEmpty());
        permissions.add("demo.use");
        assertTrue(demo.hasPermission(invocation()));
        assertEquals(List.of("two"), demo.suggest(invocation("t")));
        demo.execute(invocation());
        assertEquals("Hello Anna", PlainTextComponentSerializer.plainText().serialize(received.get(0)));
    }

    @Test
    void stoppingRemovesEverything() {
        modules.stop();
        assertTrue(handlers.isEmpty());
        assertTrue(commands.isEmpty());
    }

    @Test
    void clicksEndWhereTheirPartEnds() {
        Component all = VelocitySender.component(
                ModuleText.of("§aJoin").runCommand("/party accept").append(" or not"));
        assertEquals(2, all.children().size());
        assertEquals(ClickEvent.runCommand("/party accept"), all.children().get(0).clickEvent());
        assertNull(all.children().get(1).clickEvent());
    }

    private ServerPreConnectEvent switchTo(String server) throws Exception {
        ServerPreConnectEvent event = new ServerPreConnectEvent(player, stubServer(server), stubServer("lobby"));
        handlers.get(ServerPreConnectEvent.class).execute(event);
        return event;
    }

    private SimpleCommand.Invocation invocation(String... args) {
        return stub(SimpleCommand.Invocation.class, (p, method, a) -> switch (method.getName()) {
            case "source" -> player;
            case "arguments" -> args;
            default -> null;
        });
    }

    @SuppressWarnings("unchecked")
    private ProxyServer stubProxy() {
        EventManager events = stub(EventManager.class, (p, method, args) -> {
            if (method.getName().equals("register") && args.length == 4) {
                handlers.put((Class<?>) args[1], (EventHandler<Object>) args[3]);
            } else if (method.getName().equals("unregister")) {
                handlers.values().remove(args[1]);
            }
            return null;
        });
        CommandManager commandManager = stub(CommandManager.class, (p, method, args) -> {
            switch (method.getName()) {
                case "hasCommand":
                    return "taken".equals(args[0]);
                case "metaBuilder":
                    return metaBuilder((String) args[0]);
                case "register":
                    ((CommandMeta) args[0]).getAliases().forEach(a -> commands.put(a, (SimpleCommand) args[1]));
                    return null;
                case "unregister":
                    commands.keySet().removeAll(((CommandMeta) args[0]).getAliases());
                    return null;
                default:
                    return null;
            }
        });
        PluginManager plugins = stub(PluginManager.class, (p, method, args) -> List.of());
        return stub(ProxyServer.class, (p, method, args) -> switch (method.getName()) {
            case "getEventManager" -> events;
            case "getCommandManager" -> commandManager;
            case "getPluginManager" -> plugins;
            default -> null;
        });
    }

    private static CommandMeta.Builder metaBuilder(String name) {
        List<String> names = new ArrayList<>(List.of(name));
        return stub(CommandMeta.Builder.class, (builder, method, args) -> switch (method.getName()) {
            case "aliases" -> {
                names.addAll(Arrays.asList((String[]) args[0]));
                yield builder;
            }
            case "build" -> stub(CommandMeta.class, (p, m, a) -> m.getName().equals("getAliases") ? names : null);
            default -> builder;
        });
    }

    private static RegisteredServer stubServer(String name) {
        ServerInfo info = new ServerInfo(name, InetSocketAddress.createUnresolved("127.0.0.1", 25565));
        return stub(RegisteredServer.class, (p, method, args) -> switch (method.getName()) {
            case "getServerInfo" -> info;
            case "equals" -> p == args[0];
            case "hashCode" -> name.hashCode();
            default -> null;
        });
    }

    private Player stubPlayer() {
        UUID id = UUID.randomUUID();
        return stub(Player.class, (p, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> id;
            case "getUsername" -> "Anna";
            case "getCurrentServer" -> serverIsGone
                    ? Optional.empty()
                    : Optional.of(stub(ServerConnection.class, (c, m, a) -> null));
            case "hasPermission" -> permissions.contains(args[0]);
            case "sendMessage" -> {
                received.add((Component) args[0]);
                yield null;
            }
            default -> null;
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }
}
