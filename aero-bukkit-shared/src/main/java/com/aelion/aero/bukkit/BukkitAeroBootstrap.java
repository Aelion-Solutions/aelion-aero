package com.aelion.aero.bukkit;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.bukkit.module.BukkitModulePlatform;
import com.aelion.aero.common.AeroConstants;
import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.command.AeroCommandService;
import com.aelion.aero.common.command.AeroStatusSnapshot;
import com.aelion.aero.common.command.DrainCommandArgs;
import com.aelion.aero.common.command.MassTransferPlanner;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.config.AeroConfigLoader;
import com.aelion.aero.common.control.ConnectionTactics;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.control.ControlBroadcastResponse;
import com.aelion.aero.common.control.ControlDrainRequest;
import com.aelion.aero.common.control.ControlDrainResponse;
import com.aelion.aero.common.control.ControlPlayerEntry;
import com.aelion.aero.common.control.ProxyBackendRole;
import com.aelion.aero.common.fleet.FleetSnapshotCache;
import com.aelion.aero.common.fleet.LocalServerState;
import com.aelion.aero.common.module.ModuleManager;
import com.aelion.aero.common.module.ModuleReport;
import com.aelion.aero.common.readiness.ReadinessSnapshot;
import com.aelion.aero.common.security.ApiWhitelistGuard;
import com.aelion.aero.common.util.Strings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Shared enable/disable wiring for all Bukkit/Paper Aero backend bands.
 */
public final class BukkitAeroBootstrap {

    private final JavaPlugin plugin;
    private final AtomicReference<AeroConfig> configRef =
            new AtomicReference<>(AeroConfig.failClosed());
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
    private volatile LocalServerState localState;
    private volatile SelfStatusReporter selfStatusReporter;
    private volatile BukkitBroadcastDispatcher broadcastDispatcher;
    private volatile BukkitShutdownMessageHandler shutdownMessageHandler;
    private volatile BukkitReadinessGate readinessGate;
    private volatile ModuleManager modules;
    private final ConnectionTactics.RoundRobinState sendRoundRobin = new ConnectionTactics.RoundRobinState();

    public BukkitAeroBootstrap(JavaPlugin plugin) {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.<init>");
        this.plugin = plugin;
    }

    public AtomicReference<AeroConfig> configRef() {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.configRef");
        return configRef;
    }

    public AeroConfig config() {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.config");
        return configRef.get();
    }

    public AeroFleetService fleetService() {
        BukkitFleetService svc = fleetService;
        return svc == null ? null : svc.publicFacade();
    }

    BukkitFleetService bukkitFleetService() {
        return fleetService;
    }

    public PanelClient panelClient() {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.panelClient");
        AeroConfig cfg = configRef.get();
        PanelHttp http = getOrCreatePanelHttp(cfg);
        return http == null ? null : http.panelClient(cfg);
    }

    public boolean enableWithClassicCommands() {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.enableWithClassicCommands");
        if (!enableFleetOnly()) {
            return false;
        }
        BukkitAeroCommandExecutor executor = new BukkitAeroCommandExecutor(
                plugin,
                this);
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
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.enableFleetOnly");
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
        startModules();
        plugin.getLogger().info(AeroConstants.NAME + " enabled (fleet bridge registered)");
        return true;
    }

    private void startModules() {
        modules.start(fleetService.publicFacade());
        if (modules.report().active()) {
            selfStatusReporter.triggerNow();
        }
    }

    public ModuleReport moduleReport() {
        ModuleManager manager = modules;
        return manager == null ? ModuleReport.off() : manager.report();
    }

    public AeroCommandService.ActionResult reloadModule(String id) {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.reloadModule");
        ModuleManager manager = modules;
        String problem = manager == null ? "Modules are not running." : manager.reload(id);
        return problem == null
                ? AeroCommandService.ActionResult.ok("Module " + id + " reloaded.")
                : AeroCommandService.ActionResult.error(problem);
    }

    private void startFleet() {
        ensureRuntime();
        modules = new ModuleManager(
                plugin.getDataFolder().toPath(), config().localModules(), new BukkitModulePlatform(plugin));
        // Activate readiness gate fail-closed from tick 0 before registering services or accepting logins.
        readinessGate = new BukkitReadinessGate(
                plugin,
                configRef,
                () -> {
                    SelfStatusReporter reporter = selfStatusReporter;
                    if (reporter != null) {
                        reporter.triggerNow();
                    }
                },
                () -> shutdownMessageHandler,
                modules);
        readinessGate.start();

        if (roster == null) {
            roster = new OnlineRoster(plugin);
        }
        if (broadcastDispatcher == null) {
            broadcastDispatcher = new BukkitBroadcastDispatcher(plugin);
        }
        localState = new LocalServerState(() -> {
            SelfStatusReporter reporter = selfStatusReporter;
            if (reporter != null) {
                reporter.triggerDebounced();
            }
        });
        fleetService = new BukkitFleetService(
                plugin, configRef, () -> panelHttp, aeroIo, localState, () -> readinessGate);
        fleetService.start();
        plugin.getServer().getServicesManager().register(
                AeroFleetService.class,
                fleetService.publicFacade(),
                plugin,
                ServicePriority.Highest);
        motdTracker = new MotdTracker(plugin);
        telemetryCollector = new ServerTelemetryCollector(plugin);
        drainManager = new BukkitDrainManager(
                plugin,
                configRef,
                this::bukkitFleetService,
                () -> {
                    SelfStatusReporter reporter = selfStatusReporter;
                    if (reporter != null) {
                        reporter.triggerNow();
                    }
                });
        shutdownMessageHandler = new BukkitShutdownMessageHandler(
                plugin,
                configRef,
                this::bukkitFleetService,
                () -> drainManager != null && drainManager.isDraining());
        drainManager.setShutdownMessageHandler(shutdownMessageHandler);
        selfStatusReporter = new SelfStatusReporter(
                configRef,
                motdTracker,
                roster,
                telemetryCollector,
                drainManager,
                localState,
                this::currentReadinessSnapshot,
                () -> panelHttp,
                aeroIo,
                plugin.getLogger());
        selfStatusReporter.setModuleReport(this::moduleReport);
        selfStatusReporter.start();
        if (readinessGate.isEnabled()) {
            selfStatusReporter.triggerNow();
        }
        if (controlHttpServer != null) {
            controlHttpServer.setRoster(roster);
            controlHttpServer.setPanelClientSupplier(this::panelClient);
            controlHttpServer.setTelemetryCollector(telemetryCollector);
            controlHttpServer.setDrainManager(drainManager);
            controlHttpServer.setLocalState(localState);
            controlHttpServer.setReadinessSupplier(this::currentReadinessSnapshot);
            controlHttpServer.setShutdownMessageHandler(shutdownMessageHandler);
        }
    }

    private ReadinessSnapshot currentReadinessSnapshot() {
        BukkitReadinessGate gate = readinessGate;
        return gate == null ? ReadinessSnapshot.disabled() : gate.snapshot();
    }

    public void disable() {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.disable");
        disabled = true;
        ready.set(false);
        if (modules != null) {
            modules.stop();
            modules = null;
        }
        if (readinessGate != null) {
            readinessGate.stop();
            readinessGate = null;
        }
        if (shutdownMessageHandler != null) {
            shutdownMessageHandler.onServerDisable();
            shutdownMessageHandler.unregister();
            shutdownMessageHandler = null;
        }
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
        if (roster != null) {
            roster.stop();
            roster = null;
        }
        broadcastDispatcher = null;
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
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.reloadAeroConfig");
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
            plugin.getLogger().log(Level.SEVERE,
                    "Failed to load Aero config (enforcing fail-closed API whitelist): "
                            + Strings.sanitizeForLog(e.getMessage(), 256));
            // Never fall back to unbounded plugin.getConfig() or disable api.whitelist on parse failure.
            AeroConfig fallback = AeroConfigLoader.loadFailClosedFallback(
                    plugin.getDataFolder().toPath(),
                    previous,
                    isReload);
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
                    this::bukkitFleetService,
                    this::panelClient,
                    roster,
                    telemetryCollector,
                    drainManager,
                    localState,
                    ready::get);
        } else {
            controlHttpServer.setRoster(roster);
            controlHttpServer.setPanelClientSupplier(this::panelClient);
            controlHttpServer.setTelemetryCollector(telemetryCollector);
            controlHttpServer.setDrainManager(drainManager);
            controlHttpServer.setLocalState(localState);
            controlHttpServer.setReadinessSupplier(this::currentReadinessSnapshot);
            controlHttpServer.setShutdownMessageHandler(shutdownMessageHandler);
        }
        controlHttpServer.setReadinessSupplier(this::currentReadinessSnapshot);
        controlHttpServer.setShutdownMessageHandler(shutdownMessageHandler);
        try {
            controlHttpServer.start(config().control());
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Control API failed to start: " + e.getMessage(), e);
            throw e;
        }
    }

    public AeroStatusSnapshot statusSnapshot() {
        AeroConfig cfg = config();
        AeroConfig.ControlConfig ctrl = cfg == null ? AeroConfig.ControlConfig.disabled() : cfg.control();
        BukkitControlHttpServer ctrlSrv = controlHttpServer;
        boolean listening = ctrlSrv != null && ctrlSrv.isListening();
        String bindAddr = ctrlSrv != null && Strings.isNotBlank(ctrlSrv.bindAddress())
                ? ctrlSrv.bindAddress()
                : (ctrl.bind() + ":" + ctrl.port());

        BukkitFleetService fleet = fleetService;
        FleetSnapshotCache cache = fleet == null ? null : fleet.cache();
        PanelHttp http = panelHttp;
        long rtt = http != null ? http.lastRttMillis() : -1L;
        if (rtt < 0L && cache != null) {
            rtt = cache.lastRttMillis();
        }
        long cacheAge = -1L;
        long totalPolls = 0L;
        long etagHits = 0L;
        int serverCount = 0;
        int groupCount = 0;
        if (cache != null) {
            long fetched = cache.lastFetchedAtMs();
            if (fetched > 0L) {
                cacheAge = Math.max(0L, System.currentTimeMillis() - fetched);
            }
            totalPolls = cache.totalConditionalRequests();
            etagHits = cache.etagNotModifiedCount();
            serverCount = cache.listServers().size();
            groupCount = cache.listGroups().size();
        }

        ServerTelemetryCollector collector = telemetryCollector;
        ServerTelemetryCollector.Snapshot tele = collector == null ? null : collector.snapshot();
        Double tps1m = tele == null ? null : Double.valueOf(tele.tps1m);
        Double mspt = tele == null ? null : tele.mspt;
        Long heapUsed = tele == null ? null : Long.valueOf(tele.heapUsedMb);
        Long heapMax = tele == null ? null : Long.valueOf(tele.heapMaxMb);
        if (heapUsed == null || heapMax == null) {
            Runtime rt = Runtime.getRuntime();
            heapUsed = Long.valueOf(Math.max(0L, (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)));
            heapMax = Long.valueOf(Math.max(0L, rt.maxMemory() / (1024L * 1024L)));
        }

        OnlineRoster currentRoster = roster;
        int online = currentRoster == null ? 0 : currentRoster.size();
        int maxPlayers = currentRoster == null ? 0 : currentRoster.maxPlayers();

        BukkitDrainManager drain = drainManager;
        LocalServerState state = localState;

        return AeroStatusSnapshot.builder()
                .control(ctrl.enabled(), listening, bindAddr)
                .panel(cfg == null ? "" : cfg.panelHostForDisplay(),
                        cfg != null && cfg.isPanelConfigured(),
                        rtt)
                .fleet(cacheAge, totalPolls, etagHits, serverCount, groupCount)
                .performance(tps1m, mspt, heapUsed, heapMax)
                .players(online, maxPlayers)
                .state(
                        drain != null && drain.isDraining(),
                        drain == null ? 0 : drain.remainingSeconds(),
                        0,
                        state == null ? null : state.customState(),
                        state == null ? null : state.localJoinable())
                .build();
    }

    public List<String> liveServerNames() {
        BukkitFleetService fleet = fleetService;
        if (fleet == null) {
            return Collections.emptyList();
        }
        Set<String> names = new LinkedHashSet<String>();
        for (FleetServerSnapshot server : fleet.cache().listServers()) {
            if (server == null) {
                continue;
            }
            String name = Strings.isNotBlank(server.proxyName()) ? server.proxyName() : server.name();
            if (Strings.isNotBlank(name)) {
                names.add(name.trim());
            }
        }
        return new ArrayList<String>(names);
    }

    public List<String> liveGroupNames() {
        BukkitFleetService fleet = fleetService;
        if (fleet == null) {
            return Collections.emptyList();
        }
        Set<String> groups = new LinkedHashSet<String>();
        for (FleetGroupSnapshot group : fleet.cache().listGroups()) {
            if (group == null) {
                continue;
            }
            String name = Strings.isNotBlank(group.name()) ? group.name() : group.id();
            if (Strings.isNotBlank(name)) {
                groups.add(name.trim());
            }
        }
        return new ArrayList<String>(groups);
    }

    public AeroCommandService.ActionResult sendPlayers(String sourceSelector, String targetSelector) {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.sendPlayers");
        if (!"all".equalsIgnoreCase(sourceSelector == null ? "" : sourceSelector.trim())) {
            return AeroCommandService.ActionResult.error(
                    "Server/group source selectors are only available on proxy (/ae send). Use /aes send all <target>.");
        }
        BukkitFleetService fleet = fleetService;
        OnlineRoster currentRoster = roster;
        if (fleet == null || currentRoster == null) {
            return AeroCommandService.ActionResult.error("Fleet service unavailable.");
        }
        List<FleetServerSnapshot> servers = fleet.cache().listServers();
        List<FleetGroupSnapshot> groups = fleet.cache().listGroups();
        AeroConfig cfg = config();
        String selfId = cfg == null ? "" : cfg.serverId();
        String selfProxyName = "";
        for (FleetServerSnapshot s : servers) {
            if (s != null && Strings.isNotBlank(selfId) && selfId.equals(s.id())) {
                selfProxyName = Strings.isNotBlank(s.proxyName()) ? s.proxyName() : s.name();
                break;
            }
        }

        List<MassTransferPlanner.PlayerLocation> players = new ArrayList<MassTransferPlanner.PlayerLocation>();
        for (ControlPlayerEntry entry : currentRoster.snapshot()) {
            try {
                players.add(new MassTransferPlanner.PlayerLocation(
                        UUID.fromString(entry.getUuid()), entry.getName(), selfProxyName));
            } catch (IllegalArgumentException ignored) {
                // skip malformed uuid
            }
        }
        if (players.isEmpty()) {
            return AeroCommandService.ActionResult.ok("No online players to transfer.");
        }

        List<ConnectionTactics.Candidate> candidates = new ArrayList<ConnectionTactics.Candidate>();
        for (FleetServerSnapshot s : servers) {
            if (s == null) {
                continue;
            }
            String proxyName = Strings.isNotBlank(s.proxyName()) ? s.proxyName() : s.name();
            if (Strings.isBlank(proxyName)) {
                continue;
            }
            boolean capacityOk = s.maxPlayers() <= 0 || s.currentPlayers() < s.maxPlayers();
            candidates.add(new ConnectionTactics.Candidate(
                    proxyName,
                    s.groupId(),
                    "balance",
                    s.currentPlayers(),
                    s.maxPlayers(),
                    s.joinable() && capacityOk,
                    true,
                    ProxyBackendRole.BACKEND));
        }

        MassTransferPlanner.Plan plan = MassTransferPlanner.plan(
                "all", targetSelector, players, candidates, groups, sendRoundRobin);
        if (!plan.isOk()) {
            return AeroCommandService.ActionResult.error(plan.error());
        }

        int transferred = 0;
        int failed = 0;
        for (MassTransferPlanner.Assignment assignment : plan.assignments()) {
            if (fleet.connectPlayer(assignment.playerId(), assignment.targetServer())) {
                transferred++;
            } else {
                failed++;
            }
        }
        return AeroCommandService.ActionResult.ok(formatSendSummary(
                transferred, plan.skippedAlreadyOnTarget(), plan.skippedNoCapacity(), failed, plan.targetLabel()));
    }

    public AeroCommandService.ActionResult drainTarget(DrainCommandArgs.DrainRequest request) {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.drainTarget");
        final BukkitDrainManager drain = drainManager;
        if (drain == null || !plugin.isEnabled()) {
            return AeroCommandService.ActionResult.error("Drain manager unavailable.");
        }
        final ControlDrainRequest ctrl = new ControlDrainRequest();
        ctrl.setCancel(request.isCancel());
        ctrl.setCountdownSeconds(Integer.valueOf(request.countdownSeconds()));
        ctrl.setTargetGroup(request.targetGroup());
        ctrl.setReason(request.isCancel() ? "operator cancel" : "operator command");
        try {
            ControlDrainResponse resp;
            if (Bukkit.isPrimaryThread()) {
                resp = drain.handleDrainOnMainThread(ctrl);
            } else {
                resp = Bukkit.getScheduler()
                        .callSyncMethod(plugin, () -> drain.handleDrainOnMainThread(ctrl))
                        .get(5L, TimeUnit.SECONDS);
            }
            if (request.isCancel()) {
                return AeroCommandService.ActionResult.ok("Graceful drain cancelled.");
            }
            String targetNote = Strings.isNotBlank(request.targetGroup())
                    ? " -> group:" + request.targetGroup()
                    : "";
            return AeroCommandService.ActionResult.ok(
                    "Graceful drain active (countdown=" + resp.getCountdownSeconds()
                            + "s, online=" + resp.getRemainingPlayers() + targetNote + ").");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return AeroCommandService.ActionResult.error("Drain interrupted.");
        } catch (Exception e) {
            return AeroCommandService.ActionResult.error("Drain failed: " + e.getMessage());
        }
    }

    public AeroCommandService.ActionResult setMaintenance(DrainCommandArgs.MaintenanceRequest request) {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.setMaintenance");
        LocalServerState state = localState;
        if (state == null) {
            return AeroCommandService.ActionResult.error("Local state unavailable.");
        }
        if (request.enabled()) {
            state.setLocalState("MAINTENANCE");
            state.setLocalJoinable(false);
            return AeroCommandService.ActionResult.ok(
                    "Local maintenance ON (customState=MAINTENANCE, localJoinable=false).");
        }
        state.clearLocalJoinable();
        if ("MAINTENANCE".equals(state.customState())) {
            state.clearLocalState();
        }
        return AeroCommandService.ActionResult.ok("Local maintenance OFF.");
    }

    public AeroCommandService.ActionResult broadcast(ControlBroadcastRequest request) {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitAeroBootstrap.broadcast");
        BukkitBroadcastDispatcher dispatcher = broadcastDispatcher;
        if (dispatcher == null || !plugin.isEnabled()) {
            return AeroCommandService.ActionResult.error("Broadcast dispatcher unavailable.");
        }
        String err = request == null ? "broadcast payload is required" : request.validate();
        if (err != null) {
            return AeroCommandService.ActionResult.error(err);
        }
        try {
            ControlBroadcastResponse resp = dispatcher.dispatch(request);
            return AeroCommandService.ActionResult.ok(
                    "Broadcast (" + resp.getType() + ") sent to §f"
                            + resp.getDelivered() + "§a player(s).");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return AeroCommandService.ActionResult.error("Broadcast interrupted.");
        } catch (Exception e) {
            return AeroCommandService.ActionResult.error("Broadcast failed: " + e.getMessage());
        }
    }

    private static String formatSendSummary(
            int transferred,
            int skippedAlready,
            int skippedCapacity,
            int failed,
            String targetLabel
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("Sent §f").append(transferred).append("§a player(s) → §f").append(targetLabel).append("§a");
        List<String> notes = new ArrayList<String>();
        if (skippedAlready > 0) {
            notes.add("skipped " + skippedAlready + " already on target");
        }
        if (skippedCapacity > 0) {
            notes.add("skipped " + skippedCapacity + " (target full)");
        }
        if (failed > 0) {
            notes.add("failed " + failed);
        }
        if (!notes.isEmpty()) {
            sb.append(" §7(").append(String.join(", ", notes)).append(")");
        }
        sb.append(".");
        return sb.toString();
    }
}
