package com.aelion.aero.bukkit;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.common.AeroConstants;
import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.config.AeroConfigLoader;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Shared enable/disable wiring for all Bukkit/Paper Aero backend bands.
 */
public final class BukkitAeroBootstrap {

    private final JavaPlugin plugin;
    private final AtomicReference<AeroConfig> configRef =
            new AtomicReference<>(AeroConfig.empty());
    private final Object httpLock = new Object();
    private final AtomicBoolean ready = new AtomicBoolean(false);
    private volatile boolean disabled;
    private volatile PanelHttp panelHttp;
    private volatile AeroIo aeroIo;
    private volatile OnlineRoster roster;
    private volatile BukkitFleetService fleetService;
    private volatile BukkitControlHttpServer controlHttpServer;
    private volatile MotdTracker motdTracker;
    private volatile ServerTelemetryCollector telemetryCollector;
    private volatile BukkitDrainManager drainManager;
    private volatile SelfStatusReporter selfStatusReporter;

    public BukkitAeroBootstrap(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public AtomicReference<AeroConfig> configRef() {
        return configRef;
    }

    public AeroConfig config() {
        return configRef.get();
    }

    public BukkitFleetService fleetService() {
        return fleetService;
    }

    public PanelClient panelClient() {
        AeroConfig cfg = config();
        PanelHttp http = getOrCreatePanelHttp(cfg);
        return http == null ? null : http.panelClient(cfg);
    }

    public boolean enableWithClassicCommands() {
        if (!enableFleetOnly()) {
            return false;
        }
        BukkitAeroCommandExecutor executor = new BukkitAeroCommandExecutor(
                plugin,
                this::config,
                this::reloadAeroConfig,
                fleetService,
                this::panelClient);
        BukkitAeroCommandExecutor.register(
                plugin,
                executor,
                AeroConstants.COMMAND_BACKEND_PRIMARY);
        return true;
    }

    /**
     * Fleet + config + control API startup - caller registers Brigadier (or other) commands.
     *
     * @return {@code true} when Aero enabled cleanly; {@code false} if control port bind failed
     *         and server shutdown was requested
     */
    public boolean enableFleetOnly() {
        disabled = false;
        ready.set(false);
        loadConfigIntoRef(false);
        ensureRuntime();
        startFleet();
        ready.set(true);
        try {
            restartControlServer();
        } catch (IOException e) {
            ready.set(false);
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Aero control API is required (control.enabled=true) but failed to start: "
                            + e.getMessage()
                            + " - shutting down server to avoid running without a daemon shutdown listener.",
                    e);
            disable();
            plugin.getServer().shutdown();
            return false;
        }
        plugin.getLogger().info(AeroConstants.NAME + " enabled (fleet bridge registered)");
        return true;
    }

    private void startFleet() {
        ensureRuntime();
        if (roster == null) {
            roster = new OnlineRoster(plugin);
        }
        fleetService = new BukkitFleetService(plugin, configRef, () -> panelHttp, aeroIo);
        fleetService.start();
        plugin.getServer().getServicesManager().register(
                AeroFleetService.class,
                fleetService,
                plugin,
                ServicePriority.Normal);
        motdTracker = new MotdTracker(plugin);
        telemetryCollector = new ServerTelemetryCollector(plugin);
        drainManager = new BukkitDrainManager(
                plugin,
                configRef,
                this::fleetService,
                () -> {
                    SelfStatusReporter reporter = selfStatusReporter;
                    if (reporter != null) {
                        reporter.triggerNow();
                    }
                });
        selfStatusReporter = new SelfStatusReporter(
                configRef,
                motdTracker,
                roster,
                telemetryCollector,
                drainManager,
                () -> panelHttp,
                aeroIo,
                plugin.getLogger());
        selfStatusReporter.start();
        if (controlHttpServer != null) {
            controlHttpServer.setRoster(roster);
            controlHttpServer.setPanelClientSupplier(this::panelClient);
            controlHttpServer.setTelemetryCollector(telemetryCollector);
            controlHttpServer.setDrainManager(drainManager);
        }
    }

    public void disable() {
        disabled = true;
        ready.set(false);
        if (drainManager != null) {
            drainManager.stop();
            drainManager = null;
        }
        if (selfStatusReporter != null) {
            selfStatusReporter.stop();
            selfStatusReporter = null;
        }
        if (telemetryCollector != null) {
            telemetryCollector.stop();
            telemetryCollector = null;
        }
        if (motdTracker != null) {
            motdTracker.stop();
            motdTracker = null;
        }
        if (controlHttpServer != null) {
            controlHttpServer.stop();
            controlHttpServer = null;
        }
        plugin.getServer().getServicesManager().unregisterAll(plugin);
        if (fleetService != null) {
            fleetService.stop();
            fleetService = null;
        }
        if (aeroIo != null) {
            aeroIo.close();
            aeroIo = null;
        }
        synchronized (httpLock) {
            if (panelHttp != null) {
                panelHttp.close();
                panelHttp = null;
            }
        }
        plugin.getLogger().info(AeroConstants.NAME + " disabled");
    }

    public void reloadAeroConfig() throws IOException {
        loadConfigIntoRef(true);
        ensureRuntime();
        restartControlServer();
    }

    private void loadConfigIntoRef(boolean isReload) {
        AeroConfig previous = configRef.get();
        try {
            configRef.set(AeroConfigLoader.loadDataDirectory(
                    plugin.getDataFolder().toPath(),
                    plugin.getClass().getClassLoader(),
                    msg -> plugin.getLogger().info(msg)));
            // Keep Bukkit's FileConfiguration in sync for any callers of getConfig().
            plugin.reloadConfig();
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "Failed to load Aero config: " + e.getMessage(), e);
            AeroConfig fallback = BukkitConfigBridge.fromBukkitMerged(
                    plugin.getDataFolder().toPath(),
                    plugin.getConfig());
            // Never silently weaken an already-enabled API whitelist on a reload parse error.
            if (isReload
                    && previous != null
                    && previous.apiWhitelist().enabled()
                    && !fallback.apiWhitelist().enabled()) {
                fallback = new AeroConfig(
                        fallback.panelUrl(),
                        fallback.serverId(),
                        fallback.token(),
                        fallback.panelInsecureSsl(),
                        fallback.control(),
                        previous.apiWhitelist());
            }
            configRef.set(fallback);
        }
    }

    private void ensureRuntime() {
        getOrCreatePanelHttp(config());
        if (aeroIo == null && !disabled) {
            aeroIo = new AeroIo((msg, err) -> plugin.getLogger().log(Level.WARNING, msg, err));
        }
    }

    private PanelHttp getOrCreatePanelHttp(AeroConfig cfg) {
        if (disabled) {
            return null;
        }
        boolean insecure = cfg != null && cfg.panelInsecureSsl();
        PanelHttp current = panelHttp;
        if (current != null && current.insecureSsl() == insecure) {
            return current;
        }
        PanelHttp previous = null;
        PanelHttp next;
        synchronized (httpLock) {
            if (disabled) {
                return null;
            }
            current = panelHttp;
            if (current != null && current.insecureSsl() == insecure) {
                return current;
            }
            previous = current;
            next = new PanelHttp(insecure);
            panelHttp = next;
        }
        if (previous != null) {
            previous.closeGracefully();
        }
        return next;
    }

    /**
     * (Re)starts the loopback control HTTP server. Rethrows the underlying
     * {@link IOException} when {@code control.enabled=true} and the listener
     * cannot bind, so callers can surface the failure to admins ({@code /aes
     * reload}) or shut the server down on initial enable rather than silently
     * running without a shutdown endpoint the daemon depends on.
     */
    private void restartControlServer() throws IOException {
        if (controlHttpServer == null) {
            controlHttpServer = new BukkitControlHttpServer(
                    plugin,
                    configRef,
                    this::fleetService,
                    this::panelClient,
                    roster,
                    telemetryCollector,
                    drainManager,
                    ready::get);
        } else {
            controlHttpServer.setRoster(roster);
            controlHttpServer.setPanelClientSupplier(this::panelClient);
            controlHttpServer.setTelemetryCollector(telemetryCollector);
            controlHttpServer.setDrainManager(drainManager);
        }
        try {
            controlHttpServer.start(config().control());
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Control API failed to start: " + e.getMessage(), e);
            throw e;
        }
    }
}
