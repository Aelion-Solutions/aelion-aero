package com.aelion.aero.bungee;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.bungee.module.BungeeModulePlatform;
import com.aelion.aero.common.AeroConstants;
import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.AeroVersion;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.command.AeroCommandService;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.config.AeroConfigLoader;
import com.aelion.aero.common.control.BackendTransferHandler;
import com.aelion.aero.common.control.BackendTransferMessage;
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
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.api.scheduler.ScheduledTask;

/**
 * BungeeCord / Waterfall entry point for Aelion Aero.
 */
public final class AeroBungeePlugin extends Plugin {

    private final Object httpLock = new Object();

    private volatile AeroConfig aeroConfig = AeroConfig.failClosed();
    private volatile PanelHttp panelHttp;
    private volatile boolean closed;
    private volatile AeroIo aeroIo;
    private volatile LocalServerState localState;
    private volatile BungeeFleetService fleetService;
    private volatile PlayerSessionTracker sessionTracker;
    private volatile BungeeBroadcastDispatcher broadcastDispatcher;
    private volatile JoinQueueService joinQueueService;
    private volatile PlayerTransfers transfers;
    private volatile GroupTransfers groupTransfers;
    private volatile ModuleManager modules;
    private ProxyModuleReporter moduleReporter;
    private ScheduledTask joinQueueTickTask;
    private BackendRegistryService registryService;
    private ControlHttpServer controlHttpServer;
    private FleetNotifyService notifyService;
    private BungeeFleetNotifyBridge notifyBridge;

    @Override
    public void onEnable() {
        closed = false;
        localState = new LocalServerState();
        aeroIo = new AeroIo((msg, err) -> getLogger().log(Level.WARNING, msg, err));
        sessionTracker = new PlayerSessionTracker();
        for (ProxiedPlayer player : getProxy().getPlayers()) {
            sessionTracker.ensureConnected(player.getUniqueId());
        }
        broadcastDispatcher = new BungeeBroadcastDispatcher(getProxy());
        SlotReservations reservations = new SlotReservations();
        registryService = new BackendRegistryService(getProxy(), getLogger(), reservations);
        transfers = new PlayerTransfers(registryService, reservations, () -> joinQueueService);
        BungeeTransferBridge bridge = new BungeeTransferBridge();
        joinQueueService = new JoinQueueService(
                () -> aeroConfig.joinQueue(),
                bridge,
                reservations);
        groupTransfers = new GroupTransfers(bridge, reservations, joinQueueService);
        getProxy().registerChannel(BackendTransferMessage.CHANNEL);
        getProxy().getPluginManager().registerListener(this, new BackendTransferListener(
                new BackendTransferHandler(() -> groupTransfers, bridge)));
        registryService.setOnAppliedListener(() -> {
            JoinQueueService q = joinQueueService;
            if (q != null) {
                q.onBackendsUpdated();
            }
        });
        fleetService = new BungeeFleetService(
                getProxy(),
                getLogger(),
                this::aeroConfig,
                () -> panelHttp,
                () -> registryService,
                () -> joinQueueService,
                () -> transfers,
                () -> groupTransfers,
                localState,
                aeroIo);
        notifyService = new FleetNotifyService(this::aeroConfig, this::deliverNotify);
        notifyBridge = new BungeeFleetNotifyBridge(this, notifyService);
        notifyBridge.start();
        controlHttpServer = new ControlHttpServer(getLogger(), getProxy(), this, registryService);
        try {
            reloadAeroConfig();
        } catch (Exception e) {
            getLogger().severe("Failed to load Aero config (enforcing fail-closed API whitelist): "
                    + Strings.sanitizeForLog(e.getMessage(), 256));
            aeroConfig = AeroConfigLoader.loadFailClosedFallback(getDataFolder().toPath(), null, false);
        }
        fleetService.start();
        joinQueueTickTask = getProxy().getScheduler().schedule(this, () -> {
            JoinQueueService q = joinQueueService;
            if (q != null) {
                q.tick();
            }
        }, 500L, 500L, TimeUnit.MILLISECONDS);
        getProxy().getPluginManager().registerListener(
                this,
                new BackendPlayerRouter(
                        registryService, sessionTracker, joinQueueService, transfers, this::aeroConfig, getLogger()));
        getProxy().getPluginManager().registerCommand(this, new AeroBungeeCommand(this));
        modules = new ModuleManager(
                getDataFolder().toPath(),
                aeroConfig.localModules(),
                new BungeeModulePlatform(this, reservations, () -> aeroConfig.serverId()));
        fleetService.trustModules(modules);
        modules.start(fleetService);
        moduleReporter = new ProxyModuleReporter(this::moduleReport, this::panelClient);
        moduleReporter.start(aeroIo);
        getLogger().info(AeroConstants.NAME + " " + AeroVersion.VERSION + " enabled on BungeeCord/Waterfall");
    }

    @Override
    public void onDisable() {
        closed = true;
        BungeeShutdownMessages.disconnectAllForShutdown(getProxy(), aeroConfig);
        if (moduleReporter != null) {
            moduleReporter.stop();
            moduleReporter = null;
        }
        if (modules != null) {
            modules.stop();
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
        getLogger().info(AeroConstants.NAME + " disabled");
    }

    AeroConfig aeroConfig() {
        return aeroConfig;
    }

    public AeroFleetService fleetService() {
        return fleetService;
    }

    BungeeFleetService bungeeFleetService() {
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
        return AeroCommandService.reloadModule(modules, id);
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

    BungeeBroadcastDispatcher broadcastDispatcher() {
        return broadcastDispatcher;
    }

    JoinQueueService joinQueueService() {
        return joinQueueService;
    }

    PlayerTransfers transfers() {
        return transfers;
    }

    private final class BungeeTransferBridge implements GroupTransfers.Bridge {
        @Override
        public boolean isPlayerOnline(UUID playerId) {
            return getProxy().getPlayer(playerId) != null;
        }

        @Override
        public boolean transferPlayer(UUID playerId, String serverName) {
            ProxiedPlayer player = getProxy().getPlayer(playerId);
            if (player == null) {
                return false;
            }
            ServerInfo target = serverByName(serverName);
            if (target == null) {
                return false;
            }
            transfers.send(player, target);
            return true;
        }

        @Override
        public void sendActionBar(UUID playerId, String text) {
            ProxiedPlayer player = getProxy().getPlayer(playerId);
            if (player != null) {
                player.sendMessage(ChatMessageType.ACTION_BAR,
                        BungeeBroadcastDispatcher.fromLegacyVisualOnly("§e" + text));
            }
        }

        @Override
        public void sendChat(UUID playerId, String legacyText) {
            ProxiedPlayer player = getProxy().getPlayer(playerId);
            if (player != null) {
                player.sendMessage(BungeeBroadcastDispatcher.fromLegacyVisualOnly(legacyText));
            }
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
            ProxiedPlayer player = getProxy().getPlayer(playerId);
            ServerInfo target = serverByName(serverName);
            if (player == null || target == null) {
                return CompletableFuture.completedFuture(false);
            }
            return transfers.sendAndAwait(player, target);
        }

        private ServerInfo serverByName(String serverName) {
            ServerInfo target = getProxy().getServerInfo(serverName);
            return target != null
                    ? target
                    : getProxy().getServerInfo(BackendRegistryService.sanitizeName(serverName));
        }

        @Override
        public String currentServer(UUID playerId) {
            ProxiedPlayer player = getProxy().getPlayer(playerId);
            return player == null || player.getServer() == null
                    ? null
                    : player.getServer().getInfo().getName();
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
            BungeeFleetService fleet = fleetService;
            return fleet == null ? Collections.emptyList() : fleet.cache().listGroups();
        }

        @Override
        public String resolveCanonicalGroupKey(String groupKey) {
            if (groupKey == null || groupKey.isBlank()) {
                return null;
            }
            String needle = groupKey.trim();
            BungeeFleetService fleet = fleetService;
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
            BungeeFleetService fleet = fleetService;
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
                getDataFolder().toPath(),
                getClass().getClassLoader(),
                msg -> getLogger().info(msg));
        aeroConfig = loaded;
        getOrCreatePanelHttp(loaded);
        if (controlHttpServer != null) {
            controlHttpServer.start(loaded.control());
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
