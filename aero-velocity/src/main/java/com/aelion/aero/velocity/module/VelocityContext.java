package com.aelion.aero.velocity.module;

import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.module.ModuleContextBase;
import com.aelion.aero.common.module.ModuleScope;
import com.aelion.aero.module.ModuleCommand;
import com.aelion.aero.module.ModulePlayer;
import com.aelion.aero.module.ModuleScheduler;
import com.aelion.aero.module.ModuleTask;
import com.aelion.aero.module.ServerSwitch;
import com.aelion.aero.module.velocity.VelocityModuleContext;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

final class VelocityContext extends ModuleContextBase implements VelocityModuleContext, ModuleScheduler {

    private static final short NORMAL_PRIORITY = 0;

    private final Object aero;
    private final ProxyServer proxy;
    private final SlotReservations reservations;

    VelocityContext(Object aero, ProxyServer proxy, SlotReservations reservations, Parts parts) {
        super(parts);
        this.aero = aero;
        this.proxy = proxy;
        this.reservations = reservations;
    }

    @Override
    public ProxyServer proxy() {
        return proxy;
    }

    @Override
    public void registerListener(Object listener) {
        scope().requireOpen();
        proxy.getEventManager().register(aero, listener);
        scope().onClose(() -> proxy.getEventManager().unregisterListener(aero, listener));
    }

    @Override
    public <E> void subscribe(Class<E> event, short priority, EventHandler<E> handler) {
        scope().requireOpen();
        EventHandler<E> scoped = fired -> scope().run("an event handler", () -> handler.execute(fired));
        proxy.getEventManager().register(aero, event, priority, scoped);
        scope().onClose(() -> proxy.getEventManager().unregister(aero, scoped));
    }

    @Override
    public void onServerSwitch(Consumer<ServerSwitch> handler) {
        subscribe(ServerPreConnectEvent.class, NORMAL_PRIORITY, event -> {
            RegisteredServer from = event.getPreviousServer();
            Optional<RegisteredServer> to = event.getResult().getServer();
            if (from == null || to.isEmpty() || from.equals(to.get())) {
                return;
            }
            UUID player = event.getPlayer().getUniqueId();
            String target = to.get().getServerInfo().getName();
            Switch attempt = new Switch(
                    player, from.getServerInfo().getName(), target, reservations.holds(player, target));
            handler.accept(attempt);
            if (attempt.cancelled()) {
                event.setResult(ServerPreConnectEvent.ServerResult.denied());
            }
        });
    }

    private static final class Switch implements ServerSwitch {
        private final UUID player;
        private final String from;
        private final String to;
        private final boolean startedByAero;
        private boolean cancelled;

        Switch(UUID player, String from, String to, boolean startedByAero) {
            this.player = player;
            this.from = from;
            this.to = to;
            this.startedByAero = startedByAero;
        }

        @Override
        public UUID player() {
            return player;
        }

        @Override
        public String from() {
            return from;
        }

        @Override
        public String to() {
            return to;
        }

        @Override
        public boolean startedByAero() {
            return startedByAero;
        }

        @Override
        public void cancel() {
            cancelled = true;
        }

        @Override
        public boolean cancelled() {
            return cancelled;
        }
    }

    @Override
    public void onDisconnect(Consumer<UUID> handler) {
        subscribe(DisconnectEvent.class, NORMAL_PRIORITY, event -> handler.accept(event.getPlayer().getUniqueId()));
    }

    @Override
    public Optional<String> serverOf(UUID player) {
        return proxy.getPlayer(player)
                .flatMap(Player::getCurrentServer)
                .map(connection -> connection.getServerInfo().getName());
    }

    @Override
    public void registerCommand(ModuleCommand command) {
        scope().requireOpen();
        CommandManager commands = proxy.getCommandManager();
        if (commands.hasCommand(command.name())) {
            throw new IllegalStateException("The command /" + command.name() + " already exists");
        }
        List<String> aliases = new ArrayList<>();
        for (String alias : command.aliases()) {
            if (commands.hasCommand(alias)) {
                logger().warn("/" + alias + " already exists, so it is not a short form of /" + command.name());
            } else {
                aliases.add(alias);
            }
        }
        CommandMeta meta = commands.metaBuilder(command.name())
                .aliases(aliases.toArray(new String[0]))
                .plugin(aero)
                .build();
        commands.register(meta, new SimpleCommand() {
            @Override
            public void execute(Invocation invocation) {
                runCommand(command, VelocitySender.of(invocation.source()), invocation.arguments());
            }

            @Override
            public List<String> suggest(Invocation invocation) {
                return completeCommand(command, VelocitySender.of(invocation.source()), invocation.arguments());
            }

            @Override
            public boolean hasPermission(Invocation invocation) {
                return mayUse(command, VelocitySender.of(invocation.source()));
            }
        });
        scope().onClose(() -> commands.unregister(meta));
    }

    @Override
    public ModuleScheduler scheduler() {
        return this;
    }

    @Override
    public ModuleTask run(Runnable task) {
        return runLater(task, Duration.ZERO);
    }

    @Override
    public ModuleTask runAsync(Runnable task) {
        return run(task);
    }

    @Override
    public ModuleTask runLater(Runnable task, Duration delay) {
        return scope().schedule(task, false, scoped -> cancelling(proxy.getScheduler()
                .buildTask(aero, scoped)
                .delay(Duration.ofMillis(ModuleScope.millis(delay)))
                .schedule()));
    }

    @Override
    public ModuleTask runRepeating(Runnable task, Duration delay, Duration period) {
        return scope().schedule(task, true, scoped -> cancelling(proxy.getScheduler()
                .buildTask(aero, scoped)
                .delay(Duration.ofMillis(ModuleScope.millis(delay)))
                .repeat(Duration.ofMillis(Math.max(1L, ModuleScope.millis(period))))
                .schedule()));
    }

    private static Runnable cancelling(ScheduledTask task) {
        return task::cancel;
    }

    @Override
    public Collection<ModulePlayer> players() {
        List<ModulePlayer> players = new ArrayList<>();
        for (Player player : proxy.getAllPlayers()) {
            players.add(new VelocitySender.OfPlayer(player));
        }
        return players;
    }

    @Override
    public Optional<ModulePlayer> player(UUID id) {
        return proxy.getPlayer(id).map(VelocitySender.OfPlayer::new);
    }

    @Override
    public Optional<ModulePlayer> player(String name) {
        return proxy.getPlayer(name).map(VelocitySender.OfPlayer::new);
    }
}
