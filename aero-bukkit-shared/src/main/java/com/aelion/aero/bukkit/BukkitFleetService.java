package com.aelion.aero.bukkit;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.api.FleetSnapshot;
import com.aelion.aero.api.GroupTransferResult;
import com.aelion.aero.bukkit.event.AeroFleetUpdateEvent;
import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.BackendTransferClient;
import com.aelion.aero.common.control.BackendTransferMessage;
import com.aelion.aero.common.fleet.FleetSnapshotCache;
import com.aelion.aero.common.fleet.FleetTransferResolver;
import com.aelion.aero.common.fleet.LocalServerState;
import com.aelion.aero.common.module.ModuleManager;
import com.aelion.aero.common.readiness.ReadinessState;
import com.aelion.aero.common.security.ApiWhitelistGuard;
import com.aelion.aero.common.util.Strings;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Cached panel fleet access + BungeeCord Connect for first-party plugins.
 *
 * <p>{@link #listServers()} / {@link #listGroups()} are atomic volatile reads. Panel I/O runs on
 * {@link AeroIo}, never on the game thread.
 */
final class BukkitFleetService implements AeroFleetService, PluginMessageListener {

    private static final String BUNGEE_CHANNEL = "BungeeCord";
    private static final String DEFAULT_KICK_MESSAGE = ChatColor.YELLOW + "Kicked by Aelion Aero.";
    private static final int MAX_KICK_REASON_LENGTH = 512;
    private static final long SYNC_CALL_TIMEOUT_SECONDS = 5L;

    private final JavaPlugin plugin;
    private final Logger logger;
    private final AtomicReference<AeroConfig> configRef;
    private final FleetSnapshotCache cache;
    private final ApiWhitelistGuard whitelistGuard;
    private final AeroIo aeroIo;
    private final LocalServerState localState;
    private final Supplier<BukkitReadinessGate> readinessGateSupplier;
    private final Consumer<FleetSnapshot> bukkitEventBridge;
    private final AeroFleetService publicFacade;
    private final BackendTransferClient proxyTransfers;

    BukkitFleetService(
            JavaPlugin plugin,
            AtomicReference<AeroConfig> configRef,
            Supplier<PanelHttp> panelHttp,
            AeroIo aeroIo
    ) {
        this(plugin, configRef, panelHttp, aeroIo, new LocalServerState(), null);
    }

    BukkitFleetService(
            JavaPlugin plugin,
            AtomicReference<AeroConfig> configRef,
            Supplier<PanelHttp> panelHttp,
            AeroIo aeroIo,
            LocalServerState localState
    ) {
        this(plugin, configRef, panelHttp, aeroIo, localState, null);
    }

    BukkitFleetService(
            JavaPlugin plugin,
            AtomicReference<AeroConfig> configRef,
            Supplier<PanelHttp> panelHttp,
            AeroIo aeroIo,
            LocalServerState localState,
            Supplier<BukkitReadinessGate> readinessGateSupplier
    ) {
        this.plugin = plugin;
        this.logger = plugin == null ? Logger.getLogger(BukkitFleetService.class.getName()) : plugin.getLogger();
        this.configRef = configRef;
        this.aeroIo = aeroIo;
        this.localState = localState == null ? new LocalServerState() : localState;
        this.readinessGateSupplier = readinessGateSupplier;
        Function<AeroConfig, PanelClient> clients = config -> {
            PanelHttp http = panelHttp == null ? null : panelHttp.get();
            return http == null ? null : http.panelClient(config);
        };
        this.cache = new FleetSnapshotCache(
                configRef::get,
                clients,
                (message, thrown) -> {
                    if (thrown == null) {
                        logger.log(Level.WARNING, message);
                    } else {
                        logger.log(Level.WARNING, message, thrown);
                    }
                });
        this.bukkitEventBridge = this::dispatchFleetUpdateEvent;
        this.whitelistGuard = new ApiWhitelistGuard(
                () -> {
                    AeroConfig cfg = configRef.get();
                    return cfg == null ? AeroConfig.ApiWhitelistConfig.disabled() : cfg.apiWhitelist();
                },
                BukkitFleetService::resolvePluginName,
                (message, thrown) -> logger.log(Level.WARNING, message));
        this.proxyTransfers = new BackendTransferClient(new ProxyBridge());
        this.publicFacade = new PublicFacade(this);
    }

    /**
     * Returns a non-lifecycle {@link AeroFleetService} facade suitable for registration in Bukkit's
     * global {@code ServicesManager} without exposing {@code start()}, {@code stop()},
     * {@code lastError()}, or internal handles to third-party plugins.
     */
    AeroFleetService publicFacade() {
        return publicFacade;
    }

    private static String resolvePluginName(Class<?> callerClass) {
        if (callerClass == null) {
            return null;
        }
        try {
            JavaPlugin providing = JavaPlugin.getProvidingPlugin(callerClass);
            if (providing != null) {
                return providing.getName();
            }
        } catch (Throwable ignored) {
            // Fall through to classloader match for non-JavaPlugin loaders / test harnesses.
        }
        ClassLoader targetLoader = callerClass.getClassLoader();
        if (targetLoader == null || Bukkit.getPluginManager() == null) {
            return null;
        }
        for (Plugin p : Bukkit.getPluginManager().getPlugins()) {
            if (p != null && p.getClass().getClassLoader() == targetLoader) {
                return p.getName();
            }
        }
        return null;
    }

    /** Lets {@code api.whitelist} allow these modules by id. Only Aero itself may call this. */
    void trustModules(ModuleManager modules) {
        whitelistGuard.trustModules(modules);
    }

    void start() {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitFleetService.start");
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, BUNGEE_CHANNEL);
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, BUNGEE_CHANNEL, this);
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, BackendTransferMessage.CHANNEL, this);
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, BackendTransferMessage.CHANNEL);
        cache.addListener(bukkitEventBridge);
        cache.start(aeroIo);
    }

    void stop() {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitFleetService.stop");
        cache.removeListener(bukkitEventBridge);
        cache.stop();
        proxyTransfers.close();
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, BUNGEE_CHANNEL);
        plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, BUNGEE_CHANNEL, this);
        plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, BackendTransferMessage.CHANNEL, this);
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, BackendTransferMessage.CHANNEL);
    }

    FleetSnapshotCache cache() {
        return cache;
    }

    LocalServerState localState() {
        return localState;
    }

    private void dispatchFleetUpdateEvent(final FleetSnapshot snapshot) {
        if (!plugin.isEnabled()) {
            return;
        }
        AeroConfig cfg = configRef.get();
        if (cfg != null) {
            AeroConfig.ApiWhitelistConfig wl = cfg.apiWhitelist();
            if (wl != null
                    && wl.enabled()
                    && wl.mode() == AeroConfig.ApiWhitelistConfig.Mode.ENFORCE
                    && !wl.allowReadWithoutWhitelist()) {
                // Do not leak fleet snapshots onto Bukkit's globally observable event bus when
                // read access requires explicit whitelist authorization.
                return;
            }
        }
        if (Bukkit.isPrimaryThread()) {
            plugin.getServer().getPluginManager().callEvent(new AeroFleetUpdateEvent(snapshot));
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, new Runnable() {
                @Override
                public void run() {
                    if (plugin.isEnabled()) {
                        plugin.getServer().getPluginManager().callEvent(new AeroFleetUpdateEvent(snapshot));
                    }
                }
            });
        } catch (RuntimeException ignored) {
            // Plugin disabled concurrently while scheduling.
        }
    }

    String lastError() {
        ApiWhitelistGuard.requireInternalAeroCaller("BukkitFleetService.lastError");
        return cache.lastError();
    }

    @Override
    public boolean isConfigured() {
        whitelistGuard.checkAccess("isConfigured", true);
        AeroConfig config = configRef.get();
        return config != null && config.isPanelConfigured();
    }

    @Override
    public void refresh() {
        whitelistGuard.checkAccess("refresh", false);
        cache.refresh();
    }

    @Override
    public List<FleetServerSnapshot> listServers() {
        whitelistGuard.checkAccess("listServers", true);
        return cache.listServers();
    }

    @Override
    public List<FleetGroupSnapshot> listGroups() {
        whitelistGuard.checkAccess("listGroups", true);
        return cache.listGroups();
    }

    @Override
    public boolean connectPlayer(UUID playerId, String proxyServerName) {
        whitelistGuard.checkAccess("connectPlayer", false);
        return connectPlayerInternal(playerId, proxyServerName);
    }

    @Override
    public boolean kickPlayer(UUID playerId, String message) {
        whitelistGuard.checkAccess("kickPlayer", false);
        if (playerId == null) {
            return false;
        }
        final String reason = sanitizeKickReason(message);
        if (Bukkit.isPrimaryThread()) {
            return kickNow(playerId, reason);
        }
        if (!plugin.isEnabled()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(
                    Bukkit.getScheduler()
                            .callSyncMethod(plugin, () -> kickNow(playerId, reason))
                            .get(SYNC_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.log(Level.WARNING, "Interrupted while kicking player " + playerId, e);
            return false;
        } catch (Exception e) {
            logger.log(Level.WARNING, "Failed to kick player " + playerId, e);
            return false;
        }
    }

    static String sanitizeKickReason(String message) {
        if (Strings.isBlank(message)) {
            return DEFAULT_KICK_MESSAGE;
        }
        String sanitized = Strings.sanitizeMessage(message, MAX_KICK_REASON_LENGTH, false);
        return Strings.isBlank(sanitized) ? DEFAULT_KICK_MESSAGE : sanitized;
    }

    private static boolean kickNow(UUID playerId, String reason) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return false;
        }
        player.kickPlayer(reason);
        return true;
    }

    @Override
    public boolean transferToServer(UUID playerId, String serverIdOrName) {
        whitelistGuard.checkAccess("transferToServer", false);
        FleetServerSnapshot target = FleetTransferResolver.findServer(cache.listServers(), serverIdOrName);
        String proxy = FleetTransferResolver.proxyNameOf(target);
        return connectPlayerInternal(playerId, proxy);
    }

    @Override
    public boolean transferToGroup(UUID playerId, String groupIdOrName) {
        whitelistGuard.checkAccess("transferToGroup", false);
        FleetGroupSnapshot group = FleetTransferResolver.findGroup(cache.listGroups(), groupIdOrName);
        FleetServerSnapshot member = FleetTransferResolver.pickJoinableMember(group);
        String proxy = FleetTransferResolver.proxyNameOf(member);
        return connectPlayerInternal(playerId, proxy);
    }

    @Override
    public FleetSnapshot snapshot() {
        whitelistGuard.checkAccess("snapshot", true);
        return cache.snapshot();
    }

    @Override
    public void addFleetListener(Consumer<FleetSnapshot> listener) {
        whitelistGuard.checkAccess("addFleetListener", false);
        cache.addListener(listener);
    }

    @Override
    public void removeFleetListener(Consumer<FleetSnapshot> listener) {
        whitelistGuard.checkAccess("removeFleetListener", false);
        cache.removeListener(listener);
    }

    @Override
    public void setLocalJoinable(boolean joinable) {
        whitelistGuard.checkAccess("setLocalJoinable", false);
        localState.setLocalJoinable(joinable);
    }

    @Override
    public void clearLocalJoinable() {
        whitelistGuard.checkAccess("clearLocalJoinable", false);
        localState.clearLocalJoinable();
    }

    @Override
    public Boolean getLocalJoinable() {
        whitelistGuard.checkAccess("getLocalJoinable", true);
        return localState.localJoinable();
    }

    @Override
    public void setLocalState(String state) {
        whitelistGuard.checkAccess("setLocalState", false);
        localState.setLocalState(state);
    }

    @Override
    public void clearLocalState() {
        whitelistGuard.checkAccess("clearLocalState", false);
        localState.clearLocalState();
    }

    @Override
    public String getLocalState() {
        whitelistGuard.checkAccess("getLocalState", true);
        return localState.customState();
    }

    @Override
    public void updateGameState(String gameState, boolean joinable, String gameGroup, String mapName) {
        whitelistGuard.checkAccess("updateGameState", false);
        localState.updateGameState(gameState, joinable, gameGroup, mapName);
    }

    @Override
    public void updateGameState(String gameState, boolean joinable, String mapName) {
        whitelistGuard.checkAccess("updateGameState", false);
        localState.updateGameState(gameState, joinable, null, mapName);
    }

    @Override
    public void markReady(String signal) {
        whitelistGuard.checkAccess("markReady", false);
        BukkitReadinessGate gate = readinessGateSupplier == null ? null : readinessGateSupplier.get();
        if (gate != null) {
            gate.markReady(signal);
        }
    }

    @Override
    public void failReadiness(String reason) {
        whitelistGuard.checkAccess("failReadiness", false);
        BukkitReadinessGate gate = readinessGateSupplier == null ? null : readinessGateSupplier.get();
        if (gate != null) {
            gate.failReadiness(reason);
        }
    }

    @Override
    public boolean isReadinessGatePassed() {
        whitelistGuard.checkAccess("isReadinessGatePassed", true);
        BukkitReadinessGate gate = readinessGateSupplier == null ? null : readinessGateSupplier.get();
        return gate == null || gate.isJoinable();
    }

    @Override
    public String readinessState() {
        whitelistGuard.checkAccess("readinessState", true);
        BukkitReadinessGate gate = readinessGateSupplier == null ? null : readinessGateSupplier.get();
        return gate == null ? ReadinessState.DISABLED.name() : gate.state().name();
    }

    private boolean connectPlayerInternal(final UUID playerId, final String proxyServerName) {
        if (playerId == null || Strings.isBlank(proxyServerName)) {
            return false;
        }
        final String target = proxyServerName.trim();
        if (Bukkit.isPrimaryThread()) {
            return connectNow(playerId, target);
        }
        if (!plugin.isEnabled()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(
                    Bukkit.getScheduler()
                            .callSyncMethod(plugin, () -> connectNow(playerId, target))
                            .get(SYNC_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.log(Level.WARNING, "Interrupted while transferring player " + playerId, e);
            return false;
        } catch (Exception e) {
            logger.log(Level.WARNING, "Failed to transfer player " + playerId, e);
            return false;
        }
    }

    private boolean connectNow(UUID playerId, String proxyServerName) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return false;
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeUTF("Connect");
            out.writeUTF(proxyServerName);
            player.sendPluginMessage(plugin, BUNGEE_CHANNEL, bytes.toByteArray());
            return true;
        } catch (IOException e) {
            logger.log(Level.WARNING, "Failed to send Connect for " + player.getName(), e);
            return false;
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        // Replies on the BungeeCord channel are not needed, Aero only sends Connect there.
        if (BackendTransferMessage.CHANNEL.equals(channel)) {
            proxyTransfers.onMessage(message);
        }
    }

    @Override
    public CompletableFuture<GroupTransferResult> transferTogether(
            Collection<UUID> players, String groupIdOrName) {
        whitelistGuard.checkAccess("transferTogether", false);
        return proxyTransfers.request(BackendTransferMessage.Kind.GROUP, players, groupIdOrName);
    }

    @Override
    public CompletableFuture<GroupTransferResult> connectTogether(
            Collection<UUID> players, String proxyServerName) {
        whitelistGuard.checkAccess("connectTogether", false);
        return proxyTransfers.request(BackendTransferMessage.Kind.SERVER, players, proxyServerName);
    }

    private final class ProxyBridge implements BackendTransferClient.Bridge {
        @Override
        public boolean isPlayerHere(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline();
        }

        @Override
        public boolean send(UUID carrier, byte[] message) {
            Player player = Bukkit.getPlayer(carrier);
            // Aero proxies register the channel on every backend connection.
            if (!plugin.isEnabled() || player == null
                    || !player.getListeningPluginChannels().contains(BackendTransferMessage.CHANNEL)) {
                return false;
            }
            player.sendPluginMessage(plugin, BackendTransferMessage.CHANNEL, message);
            return true;
        }

        @Override
        public void runLater(long seconds, Runnable task) {
            Bukkit.getScheduler().runTaskLater(plugin, task, seconds * 20L);
        }
    }

    /**
     * Strictly narrow {@link AeroFleetService} wrapper registered in Bukkit's {@code ServicesManager}.
     * Exposes ONLY the public {@link AeroFleetService} contract with zero lifecycle methods.
     */
    private static final class PublicFacade implements AeroFleetService {
        private final BukkitFleetService delegate;

        private PublicFacade(BukkitFleetService delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean isConfigured() {
            return delegate.isConfigured();
        }

        @Override
        public void refresh() {
            delegate.refresh();
        }

        @Override
        public List<FleetServerSnapshot> listServers() {
            return delegate.listServers();
        }

        @Override
        public List<FleetGroupSnapshot> listGroups() {
            return delegate.listGroups();
        }

        @Override
        public boolean connectPlayer(UUID playerId, String proxyServerName) {
            return delegate.connectPlayer(playerId, proxyServerName);
        }

        @Override
        public boolean kickPlayer(UUID playerId, String message) {
            return delegate.kickPlayer(playerId, message);
        }

        @Override
        public boolean transferToServer(UUID playerId, String serverIdOrName) {
            return delegate.transferToServer(playerId, serverIdOrName);
        }

        @Override
        public boolean transferToGroup(UUID playerId, String groupIdOrName) {
            return delegate.transferToGroup(playerId, groupIdOrName);
        }

        @Override
        public CompletableFuture<GroupTransferResult> transferTogether(
                Collection<UUID> players, String groupIdOrName) {
            return delegate.transferTogether(players, groupIdOrName);
        }

        @Override
        public CompletableFuture<GroupTransferResult> connectTogether(
                Collection<UUID> players, String proxyServerName) {
            return delegate.connectTogether(players, proxyServerName);
        }

        @Override
        public FleetSnapshot snapshot() {
            return delegate.snapshot();
        }

        @Override
        public void addFleetListener(Consumer<FleetSnapshot> listener) {
            delegate.addFleetListener(listener);
        }

        @Override
        public void removeFleetListener(Consumer<FleetSnapshot> listener) {
            delegate.removeFleetListener(listener);
        }

        @Override
        public void setLocalJoinable(boolean joinable) {
            delegate.setLocalJoinable(joinable);
        }

        @Override
        public void clearLocalJoinable() {
            delegate.clearLocalJoinable();
        }

        @Override
        public Boolean getLocalJoinable() {
            return delegate.getLocalJoinable();
        }

        @Override
        public void setLocalState(String state) {
            delegate.setLocalState(state);
        }

        @Override
        public void clearLocalState() {
            delegate.clearLocalState();
        }

        @Override
        public String getLocalState() {
            return delegate.getLocalState();
        }

        @Override
        public void updateGameState(String gameState, boolean joinable, String gameGroup, String mapName) {
            delegate.updateGameState(gameState, joinable, gameGroup, mapName);
        }

        @Override
        public void updateGameState(String gameState, boolean joinable, String mapName) {
            delegate.updateGameState(gameState, joinable, mapName);
        }

        @Override
        public void markReady(String signal) {
            delegate.markReady(signal);
        }

        @Override
        public void failReadiness(String reason) {
            delegate.failReadiness(reason);
        }

        @Override
        public boolean isReadinessGatePassed() {
            return delegate.isReadinessGatePassed();
        }

        @Override
        public String readinessState() {
            return delegate.readinessState();
        }
    }
}
