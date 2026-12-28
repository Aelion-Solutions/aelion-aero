package com.aelion.aero.bukkit.module;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.SimpleCommandMap;

/** Commands that are not in plugin.yml. Bukkit has no method for that, only Paper does. */
final class BukkitCommands {

    private BukkitCommands() {
    }

    static CommandMap commandMap(Server server) {
        try {
            Method method = server.getClass().getMethod("getCommandMap");
            return (CommandMap) method.invoke(server);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("This server does not allow commands from modules", e);
        }
    }

    static void unregister(CommandMap commands, Command command) {
        command.unregister(commands);
        Map<String, Command> known = knownCommands(commands);
        for (String label : new ArrayList<String>(known.keySet())) {
            if (known.get(label) == command) {
                known.remove(label);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Command> knownCommands(CommandMap commands) {
        try {
            return (Map<String, Command>) commands.getClass().getMethod("getKnownCommands").invoke(commands);
        } catch (ReflectiveOperationException e) {
            // Spigot before 1.13 keeps them in a field only.
        }
        try {
            Field field = SimpleCommandMap.class.getDeclaredField("knownCommands");
            field.setAccessible(true);
            return (Map<String, Command>) field.get(commands);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot remove a command on this server", e);
        }
    }
}
