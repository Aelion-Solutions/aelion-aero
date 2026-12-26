package com.aelion.aero.velocity;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.api.FleetSnapshot;
import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.JoinQueueService;
import com.aelion.aero.common.fleet.FleetSnapshotCache;
import com.aelion.aero.common.fleet.FleetTransferResolver;
import com.aelion.aero.common.fleet.LocalServerState;
import com.aelion.aero.common.util.Strings;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

/**
 * Platform-neutral {@link AeroFleetService} implementation on Velocity proxies.
 */
final class VelocityFleetService implements AeroFleetService {

    private final ProxyServer proxy;
    private final Supplier<AeroConfig> configSupplier;
    private final Supplier<BackendRegistryService> registrySupplier;
    private final Supplier<JoinQueueService> joinQueueSupplier;
    private final FleetSnapshotCache cache;
    private final LocalServerState localState;
    private final AeroIo aeroIo;

    VelocityFleetService(
            ProxyServer proxy,
            Logger logger,
            Supplier<AeroConfig> configSupplier,
            Supplier<PanelHttp> panelHttpSupplier,
            Supplier<BackendRegistryService> registrySupplier,
            Supplier<JoinQueueService> joinQueueSupplier,
            LocalServerState localState,
            AeroIo aeroIo
    ) {
        this.proxy = proxy;
        this.configSupplier = configSupplier;
        this.registrySupplier = registrySupplier;
        this.joinQueueSupplier = joinQueueSupplier;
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
        AeroConfig cfg = configSupplier.get();
        return cfg != null && cfg.isPanelConfigured();
    }

    @Override
    public void refresh() {
        cache.refresh();
    }

    @Override
    public List<FleetServerSnapshot> listServers() {
        return cache.listServers();
    }

    @Override
    public List<FleetGroupSnapshot> listGroups() {
        return cache.listGroups();
    }

    @Override
    public FleetSnapshot snapshot() {
        return cache.snapshot();
    }

    @Override
    public void addFleetListener(Consumer<FleetSnapshot> listener) {
        cache.addListener(listener);
    }

    @Override
    public void removeFleetListener(Consumer<FleetSnapshot> listener) {
        cache.removeListener(listener);
    }

    @Override
    public boolean connectPlayer(UUID playerId, String proxyServerName) {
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
        player.get().createConnectionRequest(target.get()).fireAndForget();
        return true;
    }

    @Override
    public boolean kickPlayer(UUID playerId, String message) {
        if (playerId == null) {
            return false;
        }
        Optional<Player> player = proxy.getPlayer(playerId);
        if (player.isEmpty()) {
            return false;
        }
        String reason = Strings.isBlank(message) ? "Kicked by Aelion Aero." : message;
        player.get().disconnect(Component.text(reason));
        return true;
    }

    @Override
    public boolean transferToServer(UUID playerId, String serverIdOrName) {
        if (playerId == null || Strings.isBlank(serverIdOrName)) {
            return false;
        }
        FleetServerSnapshot resolved = FleetTransferResolver.findServer(cache.listServers(), serverIdOrName);
        String target = resolved != null ? FleetTransferResolver.proxyNameOf(resolved) : serverIdOrName.trim();
        return connectPlayer(playerId, target);
    }

    @Override
    public boolean transferToGroup(UUID playerId, String groupIdOrName) {
        if (playerId == null || Strings.isBlank(groupIdOrName)) {
            return false;
        }
        BackendRegistryService registry = registrySupplier == null ? null : registrySupplier.get();
        List<FleetGroupSnapshot> groups = cache.listGroups();
        if (registry != null) {
            Optional<RegisteredServer> cached = registry.resolveJoinableGroupTarget(
                    groupIdOrName, Collections.emptySet(), Collections.emptyMap(), groups);
            if (cached.isPresent()) {
                return connectPlayer(playerId, cached.get().getServerInfo().getName());
            }
        }
        FleetGroupSnapshot group = FleetTransferResolver.findGroup(groups, groupIdOrName);
        FleetServerSnapshot member = FleetTransferResolver.pickJoinableMember(group);
        if (connectPlayer(playerId, FleetTransferResolver.proxyNameOf(member))) {
            return true;
        }
        JoinQueueService queue = joinQueueSupplier == null ? null : joinQueueSupplier.get();
        if (queue != null && queue.isEnabled() && proxy.getPlayer(playerId).isPresent()) {
            return queue.enqueue(playerId, groupIdOrName).isAccepted();
        }
        return false;
    }

    @Override
    public void setLocalJoinable(boolean joinable) {
        localState.setLocalJoinable(joinable);
    }

    @Override
    public void clearLocalJoinable() {
        localState.clearLocalJoinable();
    }

    @Override
    public Boolean getLocalJoinable() {
        return localState.localJoinable();
    }

    @Override
    public void setLocalState(String state) {
        localState.setLocalState(state);
    }

    @Override
    public void clearLocalState() {
        localState.clearLocalState();
    }

    @Override
    public String getLocalState() {
        return localState.customState();
    }
}
