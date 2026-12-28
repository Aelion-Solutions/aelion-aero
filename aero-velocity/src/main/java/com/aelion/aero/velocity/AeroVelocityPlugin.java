package com.aelion.aero.velocity;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.common.AeroConstants;
import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.AeroVersion;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.command.AeroCommandService;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.config.AeroConfigLoader;
import com.aelion.aero.common.control.BackendTransferHandler;
import com.aelion.aero.common.control.ConnectionTactics;
import com.aelion.aero.common.control.GroupTransfers;
import com.aelion.aero.common.control.JoinQueueService;
import com.aelion.aero.common.control.PlayerSessionTracker;
import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.fleet.FleetNotifyService;
import com.aelion.aero.common.fleet.LocalServerState;
import com.aelion.aero.common.module.ModuleManager;
import com.aelion.aero.common.module.ModuleReport;
import com.aelion.aero.common.module.ProxyModuleReporter;
import com.aelion.aero.common.util.Strings;
import com.aelion.aero.velocity.module.VelocityModulePlatform;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.slf4j.Logger;

/**
 * Velocity entry point for Aelion Aero.
 */
@Plugin(
        id = "aelionaero",
        name = AeroConstants.NAME,
        version = AeroVersion.VERSION,
        authors = {"Aelion Solutions"},
        description = "Connects this Velocity proxy to Aelion Cloud",
        url = "https://github.com/Aelion-Solutions/aelion-aero"
)
public final class AeroVelocityPlugin {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private final Object httpLock = new Object();

    private volatile AeroConfig aeroConfig = AeroConfig.failClosed();
    private volatile PanelHttp panelHttp;
    private volatile boolean closed;
    private volatile AeroIo aeroIo;
    private volatile LocalServerState localState;
    private volatile VelocityFleetService fleetService;
    private volatile PlayerSessionTracker sessionTracker;
    private volatile VelocityBroadcastDispatcher broadcastDispatcher;
    private volatile JoinQueueService joinQueueService;
    private volatile PlayerTransfers transfers;
    private volatile GroupTransfers groupTransfers;
    private volatile ModuleManager modules;
    private ProxyModuleReporter moduleReporter;
    private ScheduledTask joinQueueTickTask;
    private BackendRegistryService registryService;
    private ControlHttpServer controlHttpServer;
    private FleetNotifyService notifyService;
    private VelocityFleetNotifyBridge notifyBridge;

    @Inject
    public AeroVelocityPlugin(
            ProxyServer proxy,
            Logger logger,
            @DataDirectory Path dataDirectory
    ) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialization(ProxyInitializeEvent event) {
        closed = false;
        localState = new LocalServerState();
        aeroIo = new AeroIo((msg, err) -> logger.warn("{}", msg, err));
        sessionTracker = new PlayerSessionTracker();
        for (Player player : proxy.getAllPlayers()) {
            sessionTracker.ensureConnected(player.getUniqueId());
        }
        broadcastDispatcher = new VelocityBroadcastDispatcher(proxy);
        SlotReservations reservations = new SlotReservations();
        registryService = new BackendRegistryService(proxy, logger, reservations);
        transfers = new PlayerTransfers(registryService, reservations, () -> joinQueueService);
        VelocityTransferBridge bridge = new VelocityTransferBridge();
        joinQueueService = new JoinQueueService(
                () -> aeroConfig.joinQueue(),
                bridge,
                reservations);
        groupTransfers = new GroupTransfers(bridge, reservations, joinQueueService);
        proxy.getChannelRegistrar().register(BackendTransferListener.CHANNEL);
        proxy.getEventManager().register(this, new BackendTransferListener(
                new BackendTransferHandler(() -> groupTransfers, bridge)));
        registryService.setOnAppliedListener(() -> {
            JoinQueueService q = joinQueueService;
            if (q != null) {
                q.onBackendsUpdated();
            }
        });
        fleetService = new VelocityFleetService(
                proxy,
                logger,
                this::aeroConfig,
                () -> panelHttp,
                () -> registryService,
                () -> joinQueueService,
                () -> transfers,
                () -> groupTransfers,
                localState,
                aeroIo);
        notifyService = new FleetNotifyService(this::aeroConfig, this::deliverNotify);
        notifyBridge = new VelocityFleetNotifyBridge(this, proxy, notifyService);
        notifyBridge.start();
        controlHttpServer = new ControlHttpServer(logger, proxy, this, registryService);
        try {
            reloadAeroConfig();
        } catch (Exception e) {
            logger.error("Failed to load Aero config (enforcing fail-closed API whitelist): {}",
                    Strings.sanitizeForLog(e.getMessage(), 256));
            aeroConfig = AeroConfigLoader.loadFailClosedFallback(dataDirectory, null, false);
        }
        fleetService.start();
        joinQueueTickTask = proxy.getScheduler().buildTask(this, () -> {
            JoinQueueService q = joinQueueService;
            if (q != null) {
                q.tick();
            }
        }).delay(500L, TimeUnit.MILLISECONDS).repeat(500L, TimeUnit.MILLISECONDS).schedule();
        proxy.getEventManager().register(
                this,
                new BackendPlayerRouter(
                        registryService, sessionTracker, joinQueueService, reservations, this::aeroConfig, logger));
        AeroVelocityCommand.register(this);
        modules = new ModuleManager(
                dataDirectory,
                aeroConfig.localModules(),
                new VelocityModulePlatform(this, proxy, logger, dataDirectory, reservations));
        modules.start(fleetService);
        moduleReporter = new ProxyModuleReporter(this::moduleReport, this::panelClient);
        moduleReporter.start(aeroIo);
        logger.info("{} enabled on {}", AeroConstants.NAME, proxy.getVersion().getName());
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        closed = true;
        VelocityShutdownMessages.disconnectAllForShutdown(proxy, aeroConfig);
        if (moduleReporter != null) {
            moduleReporter.stop();
            moduleReporter = null;
        }
        if (modules != null) {
            modules.stop();
            modules = null;
        }
        if (joinQueueTickTask != null) {
            joinQueueTickTask.cancel();
            joinQueueTickTask = null;
        }
        if (joinQueueService != null) {
            joinQueueService.clear();
            joinQueueService = null;
        }
        if (sessionTracker != null) {
            sessionTracker.clear();
            sessionTracker = null;
        }
        broadcastDispatcher = null;
        if (fleetService != null) {
            fleetService.stop();
            fleetService = null;
        }
        if (aeroIo != null) {
            aeroIo.close();
            aeroIo = null;
        }
        if (notifyBridge != null) {
            notifyBridge.stop();
            notifyBridge = null;
        }
        notifyService = null;
        if (controlHttpServer != null) {
            controlHttpServer.stop();
        }
        synchronized (httpLock) {
            if (panelHttp != null) {
                panelHttp.close();
                panelHttp = null;
            }
        }
        logger.info("{} disabled", AeroConstants.NAME);
    }

    ProxyServer proxy() {
        return proxy;
    }

    AeroConfig aeroConfig() {
        return aeroConfig;
    }

    public AeroFleetService fleetService() {
        return fleetService;
    }

    VelocityFleetService velocityFleetService() {
        return fleetService;
    }

    LocalServerState localState() {
        return localState;
    }

    PanelHttp currentPanelHttp() {
        return panelHttp;
    }

    ControlHttpServer controlHttpServer() {
        return controlHttpServer;
    }

    ModuleReport moduleReport() {
        ModuleManager manager = modules;
        return manager == null ? ModuleReport.off() : manager.report();
    }

    AeroCommandService.ActionResult reloadModule(String id) {
        ModuleManager manager = modules;
        String problem = manager == null ? "Modules are not running." : manager.reload(id);
        return problem == null
                ? AeroCommandService.ActionResult.ok("Module " + id + " reloaded.")
                : AeroCommandService.ActionResult.error(problem);
    }

    PanelClient panelClient() {
        AeroConfig cfg = aeroConfig;
        PanelHttp http = getOrCreatePanelHttp(cfg);
        return http == null ? null : http.panelClient(cfg);
    }

    BackendRegistryService registryService() {
        return registryService;
    }

    FleetNotifyService notifyService() {
        return notifyService;
    }

    PlayerSessionTracker sessionTracker() {
        return sessionTracker;
    }

    VelocityBroadcastDispatcher broadcastDispatcher() {
        return broadcastDispatcher;
    }

    JoinQueueService joinQueueService() {
        return joinQueueService;
    }

    PlayerTransfers transfers() {
        return transfers;
    }

    private final class VelocityTransferBridge implements GroupTransfers.Bridge {
        private final LegacyComponentSerializer legacy = LegacyComponentSerializer.legacySection();

        @Override
        public boolean isPlayerOnline(UUID playerId) {
            return proxy.getPlayer(playerId).isPresent();
        }

        @Override
        public boolean transferPlayer(UUID playerId, String serverName) {
            Optional<Player> player = proxy.getPlayer(playerId);
            if (player.isEmpty()) {
                return false;
            }
            Optional<RegisteredServer> target = serverByName(serverName);
            if (target.isEmpty()) {
                return false;
            }
            transfers.send(player.get(), target.get());
            return true;
        }

        @Override
        public void sendActionBar(UUID playerId, String text) {
            proxy.getPlayer(playerId).ifPresent(
                    p -> p.sendActionBar(Component.text(text, NamedTextColor.YELLOW)));
        }

        @Override
        public void sendChat(UUID playerId, String legacyText) {
            proxy.getPlayer(playerId).ifPresent(p -> p.sendMessage(legacy.deserialize(legacyText)));
        }

        @Override
        public List<ConnectionTactics.Candidate> joinableCandidatesForGroup(
                String groupKey,
                Map<String, Integer> virtualAdded
        ) {
            BackendRegistryService reg = registryService;
            if (reg == null) {
                return Collections.emptyList();
            }
            return reg.joinableCandidatesForGroup(groupKey, virtualAdded, fleetGroups());
        }

        @Override
        public CompletableFuture<Boolean> connect(UUID playerId, String serverName) {
            Optional<Player> player = proxy.getPlayer(playerId);
            Optional<RegisteredServer> target = serverByName(serverName);
            if (player.isEmpty() || target.isEmpty()) {
                return CompletableFuture.completedFuture(false);
            }
            return player.get().createConnectionRequest(target.get()).connectWithIndication();
        }

        private Optional<RegisteredServer> serverByName(String serverName) {
            return proxy.getServer(serverName)
                    .or(() -> proxy.getServer(BackendRegistryService.sanitizeName(serverName)));
        }

        @Override
        public String currentServer(UUID playerId) {
            return proxy.getPlayer(playerId)
                    .flatMap(Player::getCurrentServer)
                    .map(connection -> connection.getServerInfo().getName())
                    .orElse(null);
        }

        @Override
        public ConnectionTactics.Candidate findServer(String serverName, Map<String, Integer> heldSlots) {
            BackendRegistryService reg = registryService;
            return reg == null ? null : reg.findCandidate(serverName, heldSlots, fleetGroups());
        }

        @Override
        public int largestServerInGroup(String groupKey) {
            BackendRegistryService reg = registryService;
            return reg == null ? 0 : reg.largestServerInGroup(groupKey, fleetGroups());
        }

        private List<FleetGroupSnapshot> fleetGroups() {
            VelocityFleetService fleet = fleetService;
            return fleet == null ? Collections.emptyList() : fleet.cache().listGroups();
        }

        @Override
        public String resolveCanonicalGroupKey(String groupKey) {
            if (groupKey == null || groupKey.isBlank()) {
                return null;
            }
            String needle = groupKey.trim();
            VelocityFleetService fleet = fleetService;
            if (fleet != null) {
                for (FleetGroupSnapshot g : fleet.cache().listGroups()) {
                    if (g == null) {
                        continue;
                    }
                    if (needle.equalsIgnoreCase(g.id()) || needle.equalsIgnoreCase(g.name())) {
                        return (g.id() != null && !g.id().isBlank()) ? g.id().trim() : g.name().trim();
                    }
                }
            }
            BackendRegistryService reg = registryService;
            if (reg != null) {
                for (com.aelion.aero.common.control.BackendEntry entry : reg.snapshot().validBackends()) {
                    if (entry != null && entry.getGroupId() != null
                            && needle.equalsIgnoreCase(entry.getGroupId().trim())) {
                        return entry.getGroupId().trim();
                    }
                }
            }
            return null;
        }

        @Override
        public String resolveDisplayGroupName(String groupKey) {
            if (groupKey == null || groupKey.isBlank()) {
                return "";
            }
            String needle = groupKey.trim();
            VelocityFleetService fleet = fleetService;
            if (fleet != null) {
                for (FleetGroupSnapshot g : fleet.cache().listGroups()) {
                    if (g == null) {
                        continue;
                    }
                    if (needle.equalsIgnoreCase(g.id()) || needle.equalsIgnoreCase(g.name())) {
                        if (g.name() != null && !g.name().isBlank()) {
                            return g.name().trim();
                        }
                        if (g.id() != null && !g.id().isBlank()) {
                            return g.id().trim();
                        }
                    }
                }
            }
            return needle;
        }
    }

    private void deliverNotify(java.util.UUID playerId, String legacyLine) {
        if (notifyBridge != null) {
            notifyBridge.deliver(playerId, legacyLine);
        }
    }

    void reloadAeroConfig() throws IOException {
        AeroConfig loaded = AeroConfigLoader.loadDataDirectory(
                dataDirectory,
                getClass().getClassLoader(),
                msg -> logger.info(msg));
        aeroConfig = loaded;
        getOrCreatePanelHttp(loaded);
        if (controlHttpServer != null) {
            try {
                controlHttpServer.start(loaded.control());
            } catch (IOException e) {
                logger.error("Control API failed to start: {}", e.getMessage());
                throw e;
            }
        }
    }

    private PanelHttp getOrCreatePanelHttp(AeroConfig cfg) {
        if (closed) {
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
            if (closed) {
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
}
