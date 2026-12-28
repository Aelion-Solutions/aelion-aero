package com.aelion.aero.bukkit.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.aelion.aero.module.ModulePlayer;
import com.aelion.aero.module.ModuleText;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class BukkitContextTest {

    @Test
    void roundsDelaysUpToTicks() {
        assertEquals(0L, BukkitContext.ticks(Duration.ZERO));
        assertEquals(0L, BukkitContext.ticks(Duration.ofSeconds(-1)));
        assertEquals(1L, BukkitContext.ticks(Duration.ofMillis(1)));
        assertEquals(1L, BukkitContext.ticks(Duration.ofMillis(50)));
        assertEquals(2L, BukkitContext.ticks(Duration.ofMillis(51)));
        assertEquals(20L, BukkitContext.ticks(Duration.ofSeconds(1)));
    }

    @Test
    void clicksEndWhereTheirPartEnds() {
        BaseComponent[] components = BukkitSender.components(
                ModuleText.of("§aJoin").runCommand("/party accept").hover("§7Click me").append(" or not"));

        assertEquals(2, components.length);
        assertEquals(ClickEvent.Action.RUN_COMMAND, components[0].getClickEvent().getAction());
        assertEquals("/party accept", components[0].getClickEvent().getValue());
        assertEquals("Join", components[0].toPlainText());
        assertNull(components[1].getClickEvent());
        assertNull(components[1].getHoverEvent());
        assertEquals(" or not", components[1].toPlainText());
    }

    @Test
    void knowsPlayersFromTheConsole() {
        UUID id = UUID.randomUUID();
        Player player = stub(Player.class, (p, method, args) -> "getUniqueId".equals(method.getName()) ? id : null);
        assertEquals(id, ((ModulePlayer) BukkitSender.of(player)).id());
        assertFalse(BukkitSender.of(stub(CommandSender.class, (p, method, args) -> null)) instanceof ModulePlayer);
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    @Test
    void removesOnlyItsOwnCommand() {
        SimpleCommandMap commands = new SimpleCommandMap(null) {
            @Override
            public void setFallbackCommands() {
                // Those need a running server.
            }
        };
        Command other = command("spawn");
        Command party = command("party", "p");
        commands.register("spawn", "test", other);
        commands.register("party", "party", party);
        assertSame(party, commands.getCommand("p"));

        BukkitCommands.unregister(commands, party);

        assertNull(commands.getCommand("party"));
        assertNull(commands.getCommand("p"));
        assertNull(commands.getCommand("party:party"));
        assertSame(other, commands.getCommand("spawn"));
    }

    private static Command command(String name, String... aliases) {
        return new Command(name, "", "/" + name, aliases.length == 0
                ? Collections.<String>emptyList() : Arrays.asList(aliases)) {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                return true;
            }
        };
    }
}
