package com.aelion.aero.common.module;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.api.FleetSnapshot;
import com.aelion.aero.api.GroupTransferResult;
import com.aelion.aero.api.ServerRole;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * The fleet service as a module sees it: calls always count as the module's, and listeners go away
 * with the module.
 */
final class ModuleFleet implements AeroFleetService {

    private final AeroFleetService fleet;
    private final ModuleClassLoader loader;
    private final ModuleScope scope;
    private final Map<Consumer<FleetSnapshot>, Listener> listeners =
            new HashMap<Consumer<FleetSnapshot>, Listener>();

    ModuleFleet(AeroFleetService fleet, ModuleClassLoader loader, ModuleScope scope) {
        this.fleet = fleet;
        this.loader = loader;
        this.scope = scope;
    }

    private <T> T as(ModuleCaller.Call<T> call) {
        try {
            return ModuleCaller.call(loader, call);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void addFleetListener(Consumer<FleetSnapshot> listener) {
        if (listener == null) {
            return;
        }
        scope.requireOpen();
        Listener wrapped = new Listener(listener);
        synchronized (listeners) {
            if (listeners.containsKey(listener)) {
                return;
            }
            listeners.put(listener, wrapped);
        }
        try {
            as(() -> {
                fleet.addFleetListener(wrapped);
                return null;
            });
        } catch (RuntimeException e) {
            take(listener);
            throw e;
        }
        scope.onClose(wrapped.cleanup);
    }

    @Override
    public void removeFleetListener(Consumer<FleetSnapshot> listener) {
        Listener wrapped = take(listener);
        if (wrapped != null) {
            scope.forget(wrapped.cleanup);
            as(() -> {
                fleet.removeFleetListener(wrapped);
                return null;
            });
        }
    }

    private final class Listener implements Consumer<FleetSnapshot> {
        private final Consumer<FleetSnapshot> target;
        private final Runnable cleanup = this::remove;

        Listener(Consumer<FleetSnapshot> target) {
            this.target = target;
        }

        @Override
        public void accept(FleetSnapshot snapshot) {
            scope.run("a fleet listener", () -> target.accept(snapshot));
        }

        private void remove() {
            if (take(target) != null) {
                fleet.removeFleetListener(this);
            }
        }
    }

    private Listener take(Consumer<FleetSnapshot> listener) {
        synchronized (listeners) {
            return listeners.remove(listener);
        }
    }

    @Override
    public boolean isConfigured() {
        return as(() -> fleet.isConfigured());
    }

    @Override
    public void refresh() {
        as(() -> {
            fleet.refresh();
            return null;
        });
    }

    @Override
    public List<FleetServerSnapshot> listServers() {
        return as(() -> fleet.listServers());
    }

    @Override
    public List<FleetGroupSnapshot> listGroups() {
        return as(() -> fleet.listGroups());
    }

    @Override
    public boolean connectPlayer(UUID playerId, String proxyServerName) {
        return as(() -> fleet.connectPlayer(playerId, proxyServerName));
    }

    @Override
    public boolean kickPlayer(UUID playerId, String message) {
        return as(() -> fleet.kickPlayer(playerId, message));
    }

    @Override
    public boolean transferToServer(UUID playerId, String serverIdOrName) {
        return as(() -> fleet.transferToServer(playerId, serverIdOrName));
    }

    @Override
    public boolean transferToGroup(UUID playerId, String groupIdOrName) {
        return as(() -> fleet.transferToGroup(playerId, groupIdOrName));
    }

    @Override
    public CompletableFuture<GroupTransferResult> transferTogether(Collection<UUID> players, String groupIdOrName) {
        return as(() -> fleet.transferTogether(players, groupIdOrName));
    }

    @Override
    public CompletableFuture<GroupTransferResult> connectTogether(Collection<UUID> players, String proxyServerName) {
        return as(() -> fleet.connectTogether(players, proxyServerName));
    }

    @Override
    public boolean leaveJoinQueue(UUID playerId) {
        return as(() -> fleet.leaveJoinQueue(playerId));
    }

    @Override
    public ServerRole serverRole(String proxyServerName) {
        return as(() -> fleet.serverRole(proxyServerName));
    }

    @Override
    public FleetSnapshot snapshot() {
        return as(() -> fleet.snapshot());
    }

    @Override
    public void setLocalJoinable(boolean joinable) {
        as(() -> {
            fleet.setLocalJoinable(joinable);
            return null;
        });
    }

    @Override
    public void clearLocalJoinable() {
        as(() -> {
            fleet.clearLocalJoinable();
            return null;
        });
    }

    @Override
    public Boolean getLocalJoinable() {
        return as(() -> fleet.getLocalJoinable());
    }

    @Override
    public void setLocalState(String state) {
        as(() -> {
            fleet.setLocalState(state);
            return null;
        });
    }

    @Override
    public void clearLocalState() {
        as(() -> {
            fleet.clearLocalState();
            return null;
        });
    }

    @Override
    public String getLocalState() {
        return as(() -> fleet.getLocalState());
    }

    @Override
    public void updateGameState(String gameState, boolean joinable, String gameGroup, String mapName) {
        as(() -> {
            fleet.updateGameState(gameState, joinable, gameGroup, mapName);
            return null;
        });
    }

    @Override
    public void updateGameState(String gameState, boolean joinable, String mapName) {
        as(() -> {
            fleet.updateGameState(gameState, joinable, mapName);
            return null;
        });
    }

    @Override
    public void markReady(String signal) {
        as(() -> {
            fleet.markReady(signal);
            return null;
        });
    }

    @Override
    public void failReadiness(String reason) {
        as(() -> {
            fleet.failReadiness(reason);
            return null;
        });
    }

    @Override
    public boolean isReadinessGatePassed() {
        return as(() -> fleet.isReadinessGatePassed());
    }

    @Override
    public String readinessState() {
        return as(() -> fleet.readinessState());
    }
}
