package com.aelion.aero.bungee;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.common.control.SlotReservations;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;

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
    void connect(ProxiedPlayer player, ServerInfo target) {
        reservations.reserve(player.getUniqueId(), target.getName());
        send(player, target);
    }

    /**
     * Send the player to a joinable member of the group.
     *
     * @return {@code false} if no member has a free slot
     */
    boolean connectToGroup(ProxiedPlayer player, String groupKey, List<FleetGroupSnapshot> fleetGroups) {
        AtomicReference<ServerInfo> target = new AtomicReference<>();
        reservations.reserve(Collections.singleton(player.getUniqueId()), held -> {
            Optional<ServerInfo> picked = registry.resolveJoinableGroupTarget(
                    groupKey, Collections.emptySet(), held, fleetGroups);
            target.set(picked.orElse(null));
            return picked.map(ServerInfo::getName).orElse(null);
        });
        if (target.get() == null) {
            return false;
        }
        send(player, target.get());
        return true;
    }

    private void send(ProxiedPlayer player, ServerInfo target) {
        UUID playerId = player.getUniqueId();
        player.connect(target, (ok, error) -> {
            if (error != null || !Boolean.TRUE.equals(ok)) {
                reservations.release(playerId, target.getName());
            }
        });
    }
}
