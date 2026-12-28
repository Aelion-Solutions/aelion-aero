package com.aelion.aero.common.control;

import com.aelion.aero.api.GroupTransferResult;
import com.aelion.aero.api.GroupTransferResult.PlayerOutcome;
import com.aelion.aero.api.GroupTransferResult.Status;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Backend side of {@link BackendTransferMessage}: asks the proxy to move players and waits for the
 * result.
 */
public final class BackendTransferClient {

    /** Longer than the proxy itself waits for a player to arrive. */
    public static final long REPLY_TIMEOUT_SECONDS = 35L;

    /** Platform bridge for Bukkit (and tests). */
    public interface Bridge {
        boolean isPlayerHere(UUID playerId);

        /**
         * Send a message to the proxy over the player's connection.
         *
         * @return {@code false} if the proxy does not listen on the channel
         */
        boolean send(UUID carrier, byte[] message);

        void runLater(long seconds, Runnable task);
    }

    private final Bridge bridge;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<UUID, Pending>();

    private static final class Pending {
        final Set<UUID> players;
        final CompletableFuture<GroupTransferResult> result = new CompletableFuture<GroupTransferResult>();

        Pending(Set<UUID> players) {
            this.players = players;
        }
    }

    public BackendTransferClient(Bridge bridge) {
        this.bridge = bridge;
    }

    public CompletableFuture<GroupTransferResult> request(
            BackendTransferMessage.Kind kind,
            Collection<UUID> players,
            String target
    ) {
        Set<UUID> requested = new LinkedHashSet<UUID>();
        if (players != null) {
            requested.addAll(players);
            requested.remove(null);
        }
        UUID carrier = null;
        for (UUID player : requested) {
            if (carrier == null && bridge.isPlayerHere(player)) {
                carrier = player;
            }
        }
        String wanted = target == null ? "" : target.trim();
        if (carrier == null || wanted.isEmpty() || wanted.length() > BackendTransferMessage.MAX_TARGET_LENGTH) {
            return done(Status.NO_CAPACITY, requested);
        }
        if (requested.size() > BackendTransferMessage.MAX_PLAYERS) {
            return done(Status.TOO_LARGE, requested);
        }
        UUID id = UUID.randomUUID();
        Pending request = new Pending(requested);
        pending.put(id, request);
        byte[] message = BackendTransferMessage.encode(
                new BackendTransferMessage.Request(id, kind, wanted, requested));
        if (!bridge.send(carrier, message)) {
            pending.remove(id);
            return done(Status.UNSUPPORTED, requested);
        }
        bridge.runLater(REPLY_TIMEOUT_SECONDS, () -> giveUp(id));
        return request.result;
    }

    public void onMessage(byte[] message) {
        BackendTransferMessage.Response response = BackendTransferMessage.decodeResponse(message);
        Pending request = response == null ? null : pending.remove(response.id);
        if (request != null) {
            request.result.complete(response.result);
        }
    }

    /** Stop waiting for all answers. */
    public void close() {
        for (UUID id : pending.keySet()) {
            giveUp(id);
        }
    }

    private void giveUp(UUID id) {
        Pending request = pending.remove(id);
        if (request != null) {
            request.result.complete(withoutReply(request.players));
        }
    }

    /**
     * The proxy can only answer while someone is on this server to carry the message. So without an
     * answer, players who are gone count as moved.
     */
    private GroupTransferResult withoutReply(Set<UUID> requested) {
        Map<UUID, PlayerOutcome> outcomes = new LinkedHashMap<UUID, PlayerOutcome>();
        boolean allGone = true;
        for (UUID player : requested) {
            boolean here = bridge.isPlayerHere(player);
            allGone &= !here;
            outcomes.put(player, here ? PlayerOutcome.NOT_MOVED : PlayerOutcome.CONNECTED);
        }
        return new GroupTransferResult(allGone ? Status.CONNECTED : Status.UNCONFIRMED, null, outcomes);
    }

    private static CompletableFuture<GroupTransferResult> done(Status status, Collection<UUID> players) {
        return CompletableFuture.completedFuture(
                GroupTransferResult.of(status, players, PlayerOutcome.NOT_MOVED));
    }
}
