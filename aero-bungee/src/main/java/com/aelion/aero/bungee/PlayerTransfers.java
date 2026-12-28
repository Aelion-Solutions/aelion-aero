package com.aelion.aero.bungee;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.common.control.JoinQueueService;
import com.aelion.aero.common.control.SlotReservations;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;

/**
 * Sends players to backends and holds their slot until they arrive or fail to connect.
 */
final class PlayerTransfers {

    private final BackendRegistryService registry;
    private final SlotReservations reservations;
    private final Set<Attempt> attempts = ConcurrentHashMap.newKeySet();
    private final Supplier<JoinQueueService> joinQueueSupplier;

    PlayerTransfers(
            BackendRegistryService registry,
            SlotReservations reservations,
            Supplier<JoinQueueService> joinQueueSupplier
    ) {
        this.registry = registry;
        this.reservations = reservations;
        this.joinQueueSupplier = joinQueueSupplier;
    }

    /** Send the player to a server the caller already chose, even if it is full. */
    void connect(ProxiedPlayer player, ServerInfo target) {
        reservations.reserve(player.getUniqueId(), target.getName());
        send(player, target);
    }

    /**
     * Send the player to a joinable member of the group.
     *
     * @return {@code false} if no member has a free slot, or free slots are kept for a queued party
     */
    boolean connectToGroup(ProxiedPlayer player, String groupKey, List<FleetGroupSnapshot> fleetGroups) {
        JoinQueueService queue = joinQueueSupplier.get();
        if (queue != null && queue.holdsSlotsForParty(groupKey)) {
            return false;
        }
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

    /** Connect a player whose slot is already held, and free it if they do not arrive. */
    void send(ProxiedPlayer player, ServerInfo target) {
        UUID playerId = player.getUniqueId();
        sendAndAwait(player, target).thenAccept(arrived -> {
            if (!arrived) {
                reservations.failed(playerId, target.getName());
            }
        });
    }

    /**
     * Connect a player and complete with whether they arrived. BungeeCord reports success as soon as
     * the backend accepts the TCP connection, so this waits until the player really switched.
     */
    CompletableFuture<Boolean> sendAndAwait(ProxiedPlayer player, ServerInfo target) {
        Attempt attempt = new Attempt(player.getUniqueId(), target.getName());
        attempts.add(attempt);
        attempt.arrived.completeOnTimeout(false, SlotReservations.DEFAULT_TTL_MS, TimeUnit.MILLISECONDS);
        CompletableFuture<Boolean> result = attempt.arrived.whenComplete((ok, error) -> attempts.remove(attempt));
        player.connect(target, (ok, error) -> {
            if (error != null || !Boolean.TRUE.equals(ok)) {
                attempt.arrived.complete(false);
            }
        });
        return result;
    }

    void onArrived(UUID playerId, String serverName) {
        reservations.arrived(playerId, serverName);
        finish(playerId, serverName, true);
    }

    void onKicked(UUID playerId, String serverName) {
        if (!finish(playerId, serverName, false)) {
            // Evacuated players are not tracked as an attempt but hold a slot too.
            reservations.failed(playerId, serverName);
        }
    }

    void onDisconnected(UUID playerId) {
        finish(playerId, null, false);
        reservations.disconnected(playerId);
    }

    private boolean finish(UUID playerId, String serverName, boolean arrived) {
        boolean found = false;
        for (Attempt attempt : attempts) {
            if (attempt.playerId.equals(playerId)
                    && (serverName == null || attempt.serverName.equalsIgnoreCase(serverName))) {
                found |= attempt.arrived.complete(arrived);
            }
        }
        return found;
    }

    private static final class Attempt {
        final UUID playerId;
        final String serverName;
        final CompletableFuture<Boolean> arrived = new CompletableFuture<>();

        Attempt(UUID playerId, String serverName) {
            this.playerId = playerId;
            this.serverName = serverName;
        }
    }
}
