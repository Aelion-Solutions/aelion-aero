package com.aelion.aero.velocity;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.common.control.SlotReservations;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sends players to backends and holds their slot until they arrive or fail to connect.
 */
final class PlayerTransfers {

    private final BackendRegistryService registry;
    private final SlotReservations reservations;

    PlayerTransfers(BackendRegistryService registry, SlotReservations reservations) {
        this.registry = registry;
        this.reservations = reservations;
    }

    /** Send the player to a server the caller already chose, even if it is full. */
    void connect(Player player, RegisteredServer target) {
        reservations.reserve(player.getUniqueId(), target.getServerInfo().getName());
        send(player, target);
    }

    /**
     * Send the player to a joinable member of the group.
     *
     * @return {@code false} if no member has a free slot
     */
    boolean connectToGroup(Player player, String groupKey, List<FleetGroupSnapshot> fleetGroups) {
        AtomicReference<RegisteredServer> target = new AtomicReference<>();
        reservations.reserve(Collections.singleton(player.getUniqueId()), held -> {
            Optional<RegisteredServer> picked = registry.resolveJoinableGroupTarget(
                    groupKey, Collections.emptySet(), held, fleetGroups);
            target.set(picked.orElse(null));
            return picked.map(server -> server.getServerInfo().getName()).orElse(null);
        });
        if (target.get() == null) {
            return false;
        }
        send(player, target.get());
        return true;
    }

    /** Connect a player whose slot is already held. */
    void send(Player player, RegisteredServer target) {
        UUID playerId = player.getUniqueId();
        String serverName = target.getServerInfo().getName();
        player.createConnectionRequest(target).connectWithIndication().whenComplete((ok, error) -> {
            if (error != null || !Boolean.TRUE.equals(ok)) {
                reservations.failed(playerId, serverName);
            }
        });
    }
}
