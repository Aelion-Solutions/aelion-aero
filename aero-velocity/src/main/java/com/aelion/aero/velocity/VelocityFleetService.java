package com.aelion.aero.velocity;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.api.FleetSnapshot;
import com.aelion.aero.api.GroupTransferResult;
import com.aelion.aero.api.ServerRole;
import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.GroupTransfers;
import com.aelion.aero.common.control.JoinQueueService;
import com.aelion.aero.common.fleet.FleetSnapshotCache;
import com.aelion.aero.common.fleet.FleetTransferResolver;
import com.aelion.aero.common.fleet.LocalServerState;
import com.aelion.aero.common.module.ModuleManager;
import com.aelion.aero.common.security.ApiWhitelistGuard;
import com.aelion.aero.common.util.Strings;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

/**
 * Platform-neutral {@link AeroFleetService} implementation on Velocity proxies,
 * guarded by {@link ApiWhitelistGuard} for full parity with Bukkit/Paper.
 */
final class VelocityFleetService implements AeroFleetService {

    private final ProxyServer proxy;
    private final Supplier<AeroConfig> configSupplier;
    private final Supplier<BackendRegistryService> registrySupplier;
    private final Supplier<JoinQueueService> joinQueueSupplier;
    private final Supplier<PlayerTransfers> transfersSupplier;
    private final Supplier<GroupTransfers> groupTransfersSupplier;
    private final FleetSnapshotCache cache;
    private final ApiWhitelistGuard whitelistGuard;
    private final LocalServerState localState;
    private final AeroIo aeroIo;

    VelocityFleetService(
            ProxyServer proxy,
            Logger logger,
            Supplier<AeroConfig> configSupplier,
            Supplier<PanelHttp> panelHttpSupplier,
            Supplier<BackendRegistryService> registrySupplier,
            Supplier<JoinQueueService> joinQueueSupplier,
            Supplier<PlayerTransfers> transfersSupplier,
            Supplier<GroupTransfers> groupTransfersSupplier,
            LocalServerState localState,
            AeroIo aeroIo
    ) {
        this.proxy = proxy;
        this.configSupplier = configSupplier;
        this.registrySupplier = registrySupplier;
        this.joinQueueSupplier = joinQueueSupplier;
        this.transfersSupplier = transfersSupplier;
        this.groupTransfersSupplier = groupTransfersSupplier;
        this.localState = localState == null ? new LocalServerState() : localState;
        this.aeroIo = aeroIo;
        Function<AeroConfig, PanelClient> clientFactory = cfg -> {
            PanelHttp http = panelHttpSupplier == null ? null : panelHttpSupplier.get();
            return http == null ? null : http.panelClient(cfg);
        };
        this.cache = new FleetSnapshotCache(
                configSupplier,
                clientFactory,
                (msg, err) -> {
                    if (err == null) {
                        logger.warn("{}", msg);
                    } else {
                        logger.warn("{}", msg, err);
                    }
                });
        this.whitelistGuard = new ApiWhitelistGuard(
                () -> {
                    AeroConfig cfg = configSupplier == null ? null : configSupplier.get();
                    return cfg == null ? AeroConfig.ApiWhitelistConfig.disabled() : cfg.apiWhitelist();
                },
                this::resolvePluginName,
                (msg, err) -> logger.warn("{}", msg));
    }

    private String resolvePluginName(Class<?> callerClass) {
        if (callerClass == null || proxy == null || proxy.getPluginManager() == null) {
            return null;
        }
        ClassLoader targetLoader = callerClass.getClassLoader();
        if (targetLoader == null) {
            return null;
        }
        for (PluginContainer container : proxy.getPluginManager().getPlugins()) {
            if (container == null) {
                continue;
            }
            Optional<?> instance = container.getInstance();
            if (instance.isPresent() && instance.get().getClass().getClassLoader() == targetLoader) {
                return container.getDescription().getName().orElse(container.getDescription().getId());
            }
        }
        return null;
    }

    /** Lets {@code api.whitelist} allow these modules by id. Only Aero itself may call this. */
    void trustModules(ModuleManager modules) {
        whitelistGuard.trustModules(modules);
    }

    void start() {
        cache.start(aeroIo);
    }

    void stop() {
        cache.stop();
    }

    FleetSnapshotCache cache() {
        return cache;
    }

    LocalServerState localState() {
        return localState;
    }

    @Override
    public boolean isConfigured() {
        whitelistGuard.checkAccess("isConfigured", true);
        AeroConfig cfg = configSupplier.get();
        return cfg != null && cfg.isPanelConfigured();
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
    public boolean connectPlayer(UUID playerId, String proxyServerName) {
        whitelistGuard.checkAccess("connectPlayer", false);
        return connectPlayerInternal(playerId, proxyServerName);
    }

    private boolean connectPlayerInternal(UUID playerId, String proxyServerName) {
        if (playerId == null || Strings.isBlank(proxyServerName)) {
            return false;
        }
        Optional<Player> player = proxy.getPlayer(playerId);
        if (player.isEmpty()) {
            return false;
        }
        Optional<RegisteredServer> target = proxy.getServer(proxyServerName.trim());
        if (target.isEmpty()) {
            target = proxy.getServer(BackendRegistryService.sanitizeName(proxyServerName));
        }
        if (target.isEmpty()) {
            return false;
        }
        transfersSupplier.get().connect(player.get(), target.get());
        return true;
    }

    @Override
    public boolean kickPlayer(UUID playerId, String message) {
        whitelistGuard.checkAccess("kickPlayer", false);
        if (playerId == null) {
            return false;
        }
        Optional<Player> player = proxy.getPlayer(playerId);
        if (player.isEmpty()) {
            return false;
        }
        String reason = Strings.isBlank(message)
                ? "Kicked by Aelion Aero."
                : Strings.sanitizeMessage(message, 512, false);
        player.get().disconnect(Component.text(Strings.isBlank(reason) ? "Kicked by Aelion Aero." : reason));
        return true;
    }

    @Override
    public boolean transferToServer(UUID playerId, String serverIdOrName) {
        whitelistGuard.checkAccess("transferToServer", false);
        if (playerId == null || Strings.isBlank(serverIdOrName)) {
            return false;
        }
        FleetServerSnapshot resolved = FleetTransferResolver.findServer(cache.listServers(), serverIdOrName);
        String target = resolved != null ? FleetTransferResolver.proxyNameOf(resolved) : serverIdOrName.trim();
        return connectPlayerInternal(playerId, target);
    }

    @Override
    public boolean transferToGroup(UUID playerId, String groupIdOrName) {
        whitelistGuard.checkAccess("transferToGroup", false);
        if (playerId == null || Strings.isBlank(groupIdOrName)) {
            return false;
        }
        Optional<Player> player = proxy.getPlayer(playerId);
        if (player.isEmpty()) {
            return false;
        }
        List<FleetGroupSnapshot> groups = cache.listGroups();
        if (transfersSupplier.get().connectToGroup(player.get(), groupIdOrName, groups)) {
            return true;
        }
        // The panel snapshot does not know about held slots, so only use it for unknown groups.
        if (!registrySupplier.get().servesGroup(groupIdOrName, groups)) {
            FleetGroupSnapshot group = FleetTransferResolver.findGroup(groups, groupIdOrName);
            FleetServerSnapshot member = FleetTransferResolver.pickJoinableMember(group);
            if (connectPlayerInternal(playerId, FleetTransferResolver.proxyNameOf(member))) {
                return true;
            }
        }
        JoinQueueService queue = joinQueueSupplier == null ? null : joinQueueSupplier.get();
        if (queue != null && queue.isEnabled() && proxy.getPlayer(playerId).isPresent()) {
            return queue.enqueue(playerId, groupIdOrName).isAccepted();
        }
        return false;
    }

    @Override
    public CompletableFuture<GroupTransferResult> transferTogether(
            Collection<UUID> players, String groupIdOrName) {
        whitelistGuard.checkAccess("transferTogether", false);
        return groupTransfersSupplier.get().transferTogether(players, groupIdOrName);
    }

    @Override
    public CompletableFuture<GroupTransferResult> connectTogether(
            Collection<UUID> players, String proxyServerName) {
        whitelistGuard.checkAccess("connectTogether", false);
        return groupTransfersSupplier.get().connectTogether(players, proxyServerName);
    }

    @Override
    public boolean leaveJoinQueue(UUID playerId) {
        whitelistGuard.checkAccess("leaveJoinQueue", false);
        JoinQueueService queue = joinQueueSupplier == null ? null : joinQueueSupplier.get();
        return queue != null
                && queue.removePlayer(playerId, JoinQueueService.RemovalReason.LEAVE_COMMAND) != null;
    }

    @Override
    public ServerRole serverRole(String proxyServerName) {
        whitelistGuard.checkAccess("serverRole", true);
        return registrySupplier.get().roleOf(proxyServerName);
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

    /**
     * Enforces {@code api.whitelist} and performs a safe no-op on Velocity proxies, where game
     * rounds and arena metadata are owned by backend servers.
     */
    @Override
    public void updateGameState(String gameState, boolean joinable, String gameGroup, String mapName) {
        whitelistGuard.checkAccess("updateGameState", false);
    }

    /**
     * Enforces {@code api.whitelist} and performs a safe no-op on Velocity proxies.
     */
    @Override
    public void updateGameState(String gameState, boolean joinable, String mapName) {
        whitelistGuard.checkAccess("updateGameState", false);
    }

    @Override
    public void markReady(String signal) {
        whitelistGuard.checkAccess("markReady", false);
    }

    @Override
    public void failReadiness(String reason) {
        whitelistGuard.checkAccess("failReadiness", false);
    }

    @Override
    public boolean isReadinessGatePassed() {
        whitelistGuard.checkAccess("isReadinessGatePassed", true);
        return true;
    }

    @Override
    public String readinessState() {
        whitelistGuard.checkAccess("readinessState", true);
        return "DISABLED";
    }
}
