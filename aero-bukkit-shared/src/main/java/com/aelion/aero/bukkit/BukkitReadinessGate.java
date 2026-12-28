package com.aelion.aero.bukkit;

import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.config.ReadinessGateConfig;
import com.aelion.aero.common.control.ShutdownMessageFormatter;
import com.aelion.aero.common.module.ModuleManager;
import com.aelion.aero.common.readiness.ReadinessGate;
import com.aelion.aero.common.readiness.ReadinessSnapshot;
import com.aelion.aero.common.readiness.ReadinessState;
import com.aelion.aero.common.util.Strings;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Bukkit/Paper integration for {@link ReadinessGate}.
 *
 * <p>When enabled, activates fail-closed from tick 0 on {@code onEnable()}:
 * <ul>
 *   <li>Blocks {@link AsyncPlayerPreLoginEvent} and {@link PlayerLoginEvent} at
 *       {@link EventPriority#HIGHEST} until {@link ReadinessState#READY}.</li>
 *   <li>Verifies all configured {@code requiredPlugins} immediately after boot via
 *       {@code ServerLoadEvent} (when available on 1.13+) and a 1-tick post-enable task.</li>
 *   <li>Monitors runtime regressions via {@link PluginDisableEvent} and startup timeout via a
 *       1-second periodic check.</li>
 *   <li>On {@link ReadinessState#FAILED}, logs SEVERE, pushes status immediately, and optionally
 *       kicks connected players and shuts down cleanly after a brief status-flush window.</li>
 * </ul>
 */
final class BukkitReadinessGate implements Listener {

    /** 8 ticks (~400ms) gives async status push time to flush before JVM shutdown without hanging. */
    private static final long SHUTDOWN_FLUSH_DELAY_TICKS = 8L;
    private static final long PERIODIC_CHECK_TICKS = 20L;

    private static final Method SERVER_IS_STOPPING = findMethod(Server.class, "isStopping");
    private static final Class<? extends Event> SERVER_LOAD_EVENT_CLASS = findServerLoadEventClass();
    private static final Method ASYNC_PRE_LOGIN_DISALLOW_COMP;
    private static final Method PLAYER_LOGIN_DISALLOW_COMP;
    private static final Method PLAYER_KICK_COMP;

    static {
        Method asyncDisallow = null;
        Method loginDisallow = null;
        Method playerKick = null;
        try {
            Class<?> componentClass = Class.forName("net.kyori.adventure.text.Component");
            asyncDisallow = findMethod(
                    AsyncPlayerPreLoginEvent.class,
                    "disallow",
                    AsyncPlayerPreLoginEvent.Result.class,
                    componentClass);
            loginDisallow = findMethod(
                    PlayerLoginEvent.class,
                    "disallow",
                    PlayerLoginEvent.Result.class,
                    componentClass);
            playerKick = findMethod(Player.class, "kick", componentClass);
        } catch (Throwable ignored) {
            asyncDisallow = null;
            loginDisallow = null;
            playerKick = null;
        }
        ASYNC_PRE_LOGIN_DISALLOW_COMP = asyncDisallow;
        PLAYER_LOGIN_DISALLOW_COMP = loginDisallow;
        PLAYER_KICK_COMP = playerKick;
    }

    private final JavaPlugin plugin;
    private final Logger logger;
    private final ReadinessGate gate;
    private final Predicate<String> pluginEnabledChecker;
    private final Runnable onStatusPush;
    private final Supplier<BukkitShutdownMessageHandler> shutdownMessageHandlerSupplier;
    private final Consumer<ReadinessSnapshot> shutdownAction;
    private final AtomicBoolean shutdownInitiated = new AtomicBoolean(false);
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    private volatile BukkitTask postEnableTask;
    private volatile BukkitTask periodicTask;

    BukkitReadinessGate(
            JavaPlugin plugin,
            AtomicReference<AeroConfig> configRef,
            Runnable onStatusPush,
            Supplier<BukkitShutdownMessageHandler> shutdownMessageHandlerSupplier,
            ModuleManager modules
    ) {
        this(
                plugin,
                plugin == null ? Logger.getLogger(BukkitReadinessGate.class.getName()) : plugin.getLogger(),
                resolveConfig(configRef).withRequiredModules(modules.required()),
                System::currentTimeMillis,
                name -> modules.provides(name) || isBukkitPluginEnabled(plugin, name),
                onStatusPush,
                shutdownMessageHandlerSupplier,
                null);
    }

    /**
     * Package-private constructor for deterministic hermetic unit testing.
     */
    BukkitReadinessGate(
            JavaPlugin plugin,
            Logger logger,
            ReadinessGateConfig config,
            java.util.function.LongSupplier clockMs,
            Predicate<String> pluginEnabledChecker,
            Runnable onStatusPush,
            Supplier<BukkitShutdownMessageHandler> shutdownMessageHandlerSupplier,
            Consumer<ReadinessSnapshot> shutdownAction
    ) {
        this.plugin = plugin;
        this.logger = logger == null ? Logger.getLogger(BukkitReadinessGate.class.getName()) : logger;
        this.pluginEnabledChecker = pluginEnabledChecker != null
                ? pluginEnabledChecker
                : name -> isBukkitPluginEnabled(plugin, name);
        this.onStatusPush = onStatusPush;
        this.shutdownMessageHandlerSupplier = shutdownMessageHandlerSupplier;
        this.shutdownAction = shutdownAction != null ? shutdownAction : this::executeShutdownOnFailure;
        this.gate = new ReadinessGate(config, clockMs, new ReadinessGate.Listener() {
            @Override
            public void onReady(ReadinessSnapshot snapshot) {
                handleReady(snapshot);
            }

            @Override
            public void onFailed(ReadinessSnapshot snapshot) {
                handleFailed(snapshot);
            }
        });
    }

    private static ReadinessGateConfig resolveConfig(AtomicReference<AeroConfig> configRef) {
        AeroConfig cfg = configRef == null ? null : configRef.get();
        return cfg == null ? ReadinessGateConfig.defaults() : cfg.readinessGate();
    }

    void start() {
        if (!gate.isEnabled()) {
            return;
        }
        if (plugin == null || plugin.getServer() == null) {
            return;
        }
        PluginManager pm = plugin.getServer().getPluginManager();
        if (pm != null) {
            pm.registerEvents(this, plugin);
            registerServerLoadListener(pm);
        }
        if (plugin.getServer().getScheduler() != null) {
            postEnableTask = plugin.getServer().getScheduler().runTask(plugin, this::onPostEnableTick);
            periodicTask = plugin.getServer().getScheduler().runTaskTimer(
                    plugin,
                    this::onPeriodicTick,
                    PERIODIC_CHECK_TICKS,
                    PERIODIC_CHECK_TICKS);
        }
    }

    void stop() {
        stopped.set(true);
        gate.markStopping();
        cancelTasks();
        HandlerList.unregisterAll(this);
    }

    void markStopping() {
        gate.markStopping();
    }

    boolean isEnabled() {
        return gate.isEnabled();
    }

    ReadinessState state() {
        return gate.state();
    }

    ReadinessSnapshot snapshot() {
        return gate.snapshot();
    }

    boolean isJoinable() {
        return gate.isJoinable();
    }

    void markReady(String signal) {
        gate.markReady(signal);
    }

    void failReadiness(String reason) {
        gate.failReadiness(reason);
    }

    void onPostEnableTick() {
        if (stopped.get() || !gate.isEnabled()) {
            return;
        }
        gate.evaluatePlugins(pluginEnabledChecker, true);
    }

    void onPeriodicTick() {
        if (stopped.get() || !gate.isEnabled()) {
            cancelPeriodicTask();
            return;
        }
        if (gate.state() != ReadinessState.PENDING) {
            cancelPeriodicTask();
            return;
        }
        gate.evaluatePlugins(pluginEnabledChecker, gate.isServerLoaded());
        if (gate.state() == ReadinessState.PENDING) {
            gate.checkTimeout();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onAsyncPlayerPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event == null || !gate.shouldBlockLogins()) {
            return;
        }
        ReadinessSnapshot snap = gate.snapshot();
        String template = gate.kickMessageTemplateForCurrentState();
        disallowAsyncPreLogin(event, template, snap.reason());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerLogin(PlayerLoginEvent event) {
        if (event == null || !gate.shouldBlockLogins()) {
            return;
        }
        ReadinessSnapshot snap = gate.snapshot();
        String template = gate.kickMessageTemplateForCurrentState();
        disallowPlayerLogin(event, template, snap.reason());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        if (event == null || event.getPlugin() == null || !gate.isEnabled()) {
            return;
        }
        if (stopped.get() || gate.isStopping() || isServerStopping()) {
            return;
        }
        gate.onPluginDisabled(event.getPlugin().getName());
    }

    private void registerServerLoadListener(PluginManager pm) {
        if (SERVER_LOAD_EVENT_CLASS == null) {
            return;
        }
        try {
            pm.registerEvent(
                    SERVER_LOAD_EVENT_CLASS,
                    this,
                    EventPriority.MONITOR,
                    new EventExecutor() {
                        @Override
                        public void execute(Listener listener, Event event) throws EventException {
                            onPostEnableTick();
                        }
                    },
                    plugin,
                    false);
        } catch (Throwable ignored) {
            // Fall back cleanly to the 1-tick post-enable task.
        }
    }

    private static boolean isBukkitPluginEnabled(JavaPlugin plugin, String requiredName) {
        if (plugin == null || plugin.getServer() == null || plugin.getServer().getPluginManager() == null) {
            return false;
        }
        PluginManager pm = plugin.getServer().getPluginManager();
        Plugin exact = pm.getPlugin(requiredName);
        if (exact != null) {
            return exact.isEnabled();
        }
        Plugin[] all = pm.getPlugins();
        if (all != null) {
            for (Plugin p : all) {
                if (p != null && p.getName() != null && p.getName().equalsIgnoreCase(requiredName)) {
                    return p.isEnabled();
                }
            }
        }
        return false;
    }

    private void handleReady(ReadinessSnapshot snapshot) {
        cancelPeriodicTask();
        logger.info("Readiness gate PASSED");
        triggerStatusPush();
    }

    private void handleFailed(ReadinessSnapshot snapshot) {
        cancelPeriodicTask();
        logger.severe("Readiness gate FAILED: " + Strings.sanitizeForLog(snapshot.reason(), 512));
        triggerStatusPush();
        if (gate.config().actionOnFailure() == ReadinessGateConfig.ActionOnFailure.SHUTDOWN
                && shutdownInitiated.compareAndSet(false, true)) {
            shutdownAction.accept(snapshot);
        }
    }

    private void triggerStatusPush() {
        if (onStatusPush != null) {
            try {
                onStatusPush.run();
            } catch (RuntimeException ignored) {
                // Never block readiness state machine transitions on telemetry push errors.
            }
        }
    }

    private void executeShutdownOnFailure(final ReadinessSnapshot snapshot) {
        BukkitShutdownMessageHandler handler =
                shutdownMessageHandlerSupplier == null ? null : shutdownMessageHandlerSupplier.get();
        if (handler != null) {
            handler.markShutdownRequested();
        }
        if (plugin == null || plugin.getServer() == null) {
            return;
        }
        final String template = gate.config().failedKickMessage();
        final String reason = snapshot == null ? "" : snapshot.reason();
        final Runnable kickOnline = new Runnable() {
            @Override
            public void run() {
                Collection<? extends Player> online = new ArrayList<Player>(plugin.getServer().getOnlinePlayers());
                for (Player p : online) {
                    if (p != null && p.isOnline()) {
                        kickPlayerWithTemplate(p, template, reason);
                    }
                }
            }
        };
        final Runnable shutdownNow = new Runnable() {
            @Override
            public void run() {
                kickOnline.run();
                plugin.getServer().shutdown();
            }
        };

        if (!plugin.isEnabled()) {
            if (Bukkit.isPrimaryThread()) {
                shutdownNow.run();
            }
            return;
        }
        try {
            if (Bukkit.isPrimaryThread()) {
                kickOnline.run();
            } else {
                plugin.getServer().getScheduler().runTask(plugin, kickOnline);
            }
            plugin.getServer().getScheduler().runTaskLater(plugin, shutdownNow, SHUTDOWN_FLUSH_DELAY_TICKS);
        } catch (RuntimeException e) {
            if (Bukkit.isPrimaryThread()) {
                shutdownNow.run();
            }
        }
    }

    static void disallowAsyncPreLogin(AsyncPlayerPreLoginEvent event, String template, String reason) {
        if (ASYNC_PRE_LOGIN_DISALLOW_COMP != null && BukkitBroadcastDispatcher.hasAdventureMiniMessage()) {
            String mini = ShutdownMessageFormatter.formatMiniMessage(template, "", "", reason, "");
            Object component = BukkitBroadcastDispatcher.deserializeSafeMiniMessage(mini);
            if (component != null) {
                try {
                    ASYNC_PRE_LOGIN_DISALLOW_COMP.invoke(event, AsyncPlayerPreLoginEvent.Result.KICK_OTHER, component);
                    return;
                } catch (Throwable ignored) {
                    // Fall through to legacy disallow.
                }
            }
        }
        String legacy = ShutdownMessageFormatter.formatLegacy(
                template, "", "", reason, "", BukkitBroadcastDispatcher.supportsLegacyHex());
        event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, legacy);
    }

    static void disallowPlayerLogin(PlayerLoginEvent event, String template, String reason) {
        if (PLAYER_LOGIN_DISALLOW_COMP != null && BukkitBroadcastDispatcher.hasAdventureMiniMessage()) {
            String mini = ShutdownMessageFormatter.formatMiniMessage(template, "", "", reason, "");
            Object component = BukkitBroadcastDispatcher.deserializeSafeMiniMessage(mini);
            if (component != null) {
                try {
                    PLAYER_LOGIN_DISALLOW_COMP.invoke(event, PlayerLoginEvent.Result.KICK_OTHER, component);
                    return;
                } catch (Throwable ignored) {
                    // Fall through to legacy disallow.
                }
            }
        }
        String legacy = ShutdownMessageFormatter.formatLegacy(
                template, "", "", reason, "", BukkitBroadcastDispatcher.supportsLegacyHex());
        event.disallow(PlayerLoginEvent.Result.KICK_OTHER, legacy);
    }

    private static void kickPlayerWithTemplate(Player player, String template, String reason) {
        if (PLAYER_KICK_COMP != null && BukkitBroadcastDispatcher.hasAdventureMiniMessage()) {
            String mini = ShutdownMessageFormatter.formatMiniMessage(template, "", "", reason, "");
            Object component = BukkitBroadcastDispatcher.deserializeSafeMiniMessage(mini);
            if (component != null) {
                try {
                    PLAYER_KICK_COMP.invoke(player, component);
                    return;
                } catch (Throwable ignored) {
                    // Fall through to legacy kickPlayer.
                }
            }
        }
        String legacy = ShutdownMessageFormatter.formatLegacy(
                template, "", "", reason, "", BukkitBroadcastDispatcher.supportsLegacyHex());
        player.kickPlayer(legacy);
    }

    private boolean isServerStopping() {
        if (SERVER_IS_STOPPING == null || plugin == null || plugin.getServer() == null) {
            return false;
        }
        try {
            Object res = SERVER_IS_STOPPING.invoke(plugin.getServer());
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void cancelTasks() {
        BukkitTask post = postEnableTask;
        postEnableTask = null;
        if (post != null) {
            post.cancel();
        }
        cancelPeriodicTask();
    }

    private void cancelPeriodicTask() {
        BukkitTask periodic = periodicTask;
        periodicTask = null;
        if (periodic != null) {
            periodic.cancel();
        }
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Event> findServerLoadEventClass() {
        try {
            Class<?> cls = Class.forName("org.bukkit.event.server.ServerLoadEvent");
            if (Event.class.isAssignableFrom(cls)) {
                return (Class<? extends Event>) cls;
            }
        } catch (Throwable ignored) {
            // Spigot/Bukkit 1.8 - 1.12 does not include ServerLoadEvent.
        }
        return null;
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
