package com.aelion.aero.bukkit.module;

import com.aelion.aero.common.module.ModuleContextBase;
import com.aelion.aero.common.module.ModuleScope;
import com.aelion.aero.module.ModuleCommand;
import com.aelion.aero.module.ModulePlayer;
import com.aelion.aero.module.ModuleScheduler;
import com.aelion.aero.module.ModuleTask;
import com.aelion.aero.module.bukkit.BukkitModuleContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

final class BukkitContext extends ModuleContextBase implements BukkitModuleContext, ModuleScheduler {

    private static final long MILLIS_PER_TICK = 50L;

    private final JavaPlugin aero;

    BukkitContext(JavaPlugin aero, Parts parts) {
        super(parts);
        this.aero = aero;
    }

    @Override
    public Plugin plugin() {
        return aero;
    }

    @Override
    public void registerListener(Listener listener) {
        scope().requireOpen();
        // First, because registering may fail after some of the listener's methods.
        scope().onClose(() -> HandlerList.unregisterAll(listener));
        aero.getServer().getPluginManager().registerEvents(listener, aero);
    }

    @Override
    public void registerCommand(ModuleCommand command) {
        scope().requireOpen();
        CommandMap commands = BukkitCommands.commandMap(aero.getServer());
        if (commands.getCommand(command.name()) != null) {
            throw new IllegalStateException("The command /" + command.name() + " already exists");
        }
        List<String> aliases = new ArrayList<String>();
        for (String alias : command.aliases()) {
            if (commands.getCommand(alias) == null) {
                aliases.add(alias);
            } else {
                logger().warn("/" + alias + " already exists, so it is not a short form of /" + command.name());
            }
        }
        Command registered = new BukkitCommand(command, aliases);
        commands.register(command.name(), id(), registered);
        scope().onClose(() -> BukkitCommands.unregister(commands, registered));
    }

    private final class BukkitCommand extends Command {
        private final ModuleCommand command;

        BukkitCommand(ModuleCommand command, List<String> aliases) {
            super(command.name(), "Command of the Aero module " + id(), "/" + command.name(), aliases);
            this.command = command;
            setPermission(command.permission());
        }

        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            runCommand(command, BukkitSender.of(sender), args);
            return true;
        }

        @Override
        public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
            return completeCommand(command, BukkitSender.of(sender), args);
        }
    }

    @Override
    public ModuleScheduler scheduler() {
        return this;
    }

    private BukkitScheduler bukkit() {
        return aero.getServer().getScheduler();
    }

    @Override
    public ModuleTask run(Runnable task) {
        return scope().schedule(task, false, scoped -> cancelling(bukkit().runTask(aero, scoped)));
    }

    @Override
    public ModuleTask runLater(Runnable task, Duration delay) {
        return scope().schedule(task, false,
                scoped -> cancelling(bukkit().runTaskLater(aero, scoped, ticks(delay))));
    }

    @Override
    public ModuleTask runRepeating(Runnable task, Duration delay, Duration period) {
        return scope().schedule(task, true, scoped -> cancelling(
                bukkit().runTaskTimer(aero, scoped, ticks(delay), Math.max(1L, ticks(period)))));
    }

    @Override
    public ModuleTask runAsync(Runnable task) {
        return scope().schedule(task, false, scoped -> cancelling(bukkit().runTaskAsynchronously(aero, scoped)));
    }

    private static Runnable cancelling(BukkitTask task) {
        return task::cancel;
    }

    static long ticks(Duration delay) {
        return (ModuleScope.millis(delay) + MILLIS_PER_TICK - 1L) / MILLIS_PER_TICK;
    }

    @Override
    public Collection<ModulePlayer> players() {
        List<ModulePlayer> players = new ArrayList<ModulePlayer>();
        for (Player player : aero.getServer().getOnlinePlayers()) {
            players.add(new BukkitSender.OfPlayer(player));
        }
        return players;
    }

    @Override
    public Optional<ModulePlayer> player(UUID id) {
        return found(aero.getServer().getPlayer(id));
    }

    @Override
    public Optional<ModulePlayer> player(String name) {
        return found(aero.getServer().getPlayerExact(name));
    }

    private static Optional<ModulePlayer> found(Player player) {
        return player == null ? Optional.<ModulePlayer>empty() : Optional.of(new BukkitSender.OfPlayer(player));
    }
}
