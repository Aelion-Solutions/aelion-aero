package com.aelion.aero.bungee.module;

import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.module.ModuleContextBase;
import com.aelion.aero.common.module.ModuleScope;
import com.aelion.aero.common.module.SwitchAttempt;
import com.aelion.aero.module.ModuleCommand;
import com.aelion.aero.module.ModulePlayer;
import com.aelion.aero.module.ModuleScheduler;
import com.aelion.aero.module.ModuleTask;
import com.aelion.aero.module.ServerSwitch;
import com.aelion.aero.module.bungee.BungeeModuleContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.PlayerDisconnectEvent;
import net.md_5.bungee.api.event.ServerConnectEvent;
import net.md_5.bungee.api.plugin.Command;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.api.plugin.PluginManager;
import net.md_5.bungee.api.plugin.TabExecutor;
import net.md_5.bungee.api.scheduler.ScheduledTask;
import net.md_5.bungee.event.EventHandler;

final class BungeeContext extends ModuleContextBase implements BungeeModuleContext, ModuleScheduler {

    private final Plugin aero;
    private final SlotReservations reservations;

    BungeeContext(Plugin aero, SlotReservations reservations, Parts parts) {
        super(parts);
        this.aero = aero;
        this.reservations = reservations;
    }

    @Override
    public ProxyServer proxy() {
        return aero.getProxy();
    }

    private PluginManager plugins() {
        return proxy().getPluginManager();
    }

    @Override
    public void registerListener(Listener listener) {
        scope().requireOpen();
        // First, because registering may fail after some of the listener's methods.
        scope().onClose(() -> plugins().unregisterListener(listener));
        plugins().registerListener(aero, listener);
    }

    @Override
    public void onServerSwitch(Consumer<ServerSwitch> handler) {
        registerListener(new SwitchListener(handler));
    }

    @Override
    public void onDisconnect(Consumer<UUID> handler) {
        registerListener(new DisconnectListener(handler));
    }

    public final class SwitchListener implements Listener {
        private final Consumer<ServerSwitch> handler;

        private SwitchListener(Consumer<ServerSwitch> handler) {
            this.handler = handler;
        }

        @EventHandler
        public void onServerConnect(ServerConnectEvent event) {
            Server current = event.getPlayer().getServer();
            ServerInfo to = event.getTarget();
            if (event.isCancelled() || current == null || to == null || !canStay(event.getReason())
                    || current.getInfo().getName().equals(to.getName())) {
                return;
            }
            UUID player = event.getPlayer().getUniqueId();
            SwitchAttempt attempt = new SwitchAttempt(player, current.getInfo().getName(), to.getName(),
                    reservations.holds(player, to.getName()));
            scope().run("a server switch handler", () -> handler.accept(attempt));
            if (attempt.cancelled()) {
                event.setCancelled(true);
            }
        }
    }

    /** Whether the player still has a server to stay on if the switch is cancelled. */
    private static boolean canStay(ServerConnectEvent.Reason reason) {
        return switch (reason) {
            case JOIN_PROXY, LOBBY_FALLBACK, SERVER_DOWN_REDIRECT, KICK_REDIRECT -> false;
            default -> true;
        };
    }

    public final class DisconnectListener implements Listener {
        private final Consumer<UUID> handler;

        private DisconnectListener(Consumer<UUID> handler) {
            this.handler = handler;
        }

        @EventHandler
        public void onDisconnect(PlayerDisconnectEvent event) {
            scope().run("a disconnect handler", () -> handler.accept(event.getPlayer().getUniqueId()));
        }
    }

    @Override
    public Optional<String> serverOf(UUID player) {
        return Optional.ofNullable(proxy().getPlayer(player))
                .map(ProxiedPlayer::getServer)
                .map(server -> server.getInfo().getName());
    }

    @Override
    public void registerCommand(ModuleCommand command) {
        scope().requireOpen();
        if (exists(command.name())) {
            throw new IllegalStateException("The command /" + command.name() + " already exists");
        }
        List<String> aliases = new ArrayList<>();
        for (String alias : command.aliases()) {
            if (exists(alias)) {
                logger().warn("/" + alias + " already exists, so it is not a short form of /" + command.name());
            } else {
                aliases.add(alias);
            }
        }
        Command registered = new BungeeCommand(command, aliases.toArray(new String[0]));
        plugins().registerCommand(aero, registered);
        scope().onClose(() -> plugins().unregisterCommand(registered));
    }

    private boolean exists(String command) {
        return plugins().isExecutableCommand(command, proxy().getConsole());
    }

    private final class BungeeCommand extends Command implements TabExecutor {
        private final ModuleCommand command;

        BungeeCommand(ModuleCommand command, String[] aliases) {
            super(command.name(), command.permission(), aliases);
            this.command = command;
        }

        @Override
        public void execute(CommandSender sender, String[] args) {
            runCommand(command, BungeeSender.of(sender), args);
        }

        @Override
        public Iterable<String> onTabComplete(CommandSender sender, String[] args) {
            return completeCommand(command, BungeeSender.of(sender), args);
        }
    }

    @Override
    public ModuleScheduler scheduler() {
        return this;
    }

    @Override
    public ModuleTask run(Runnable task) {
        return scope().schedule(task, false,
                scoped -> cancelling(proxy().getScheduler().runAsync(aero, scoped)));
    }

    @Override
    public ModuleTask runAsync(Runnable task) {
        return run(task);
    }

    @Override
    public ModuleTask runLater(Runnable task, Duration delay) {
        return scope().schedule(task, false, scoped -> cancelling(proxy().getScheduler().schedule(
                aero, scoped, ModuleScope.millis(delay), TimeUnit.MILLISECONDS)));
    }

    @Override
    public ModuleTask runRepeating(Runnable task, Duration delay, Duration period) {
        return scope().schedule(task, true, scoped -> cancelling(proxy().getScheduler().schedule(
                aero,
                scoped,
                ModuleScope.millis(delay),
                Math.max(1L, ModuleScope.millis(period)),
                TimeUnit.MILLISECONDS)));
    }

    private static Runnable cancelling(ScheduledTask task) {
        return task::cancel;
    }

    @Override
    public Collection<ModulePlayer> players() {
        List<ModulePlayer> players = new ArrayList<>();
        for (ProxiedPlayer player : proxy().getPlayers()) {
            players.add(new BungeeSender.OfPlayer(player));
        }
        return players;
    }

    @Override
    public Optional<ModulePlayer> player(UUID id) {
        return Optional.ofNullable(proxy().getPlayer(id)).map(BungeeSender.OfPlayer::new);
    }

    @Override
    public Optional<ModulePlayer> player(String name) {
        return Optional.ofNullable(proxy().getPlayer(name)).map(BungeeSender.OfPlayer::new);
    }
}
