package com.aelion.aero.common.control;

import com.aelion.aero.api.GroupTransferResult;
import com.aelion.aero.api.GroupTransferResult.PlayerOutcome;
import com.aelion.aero.api.GroupTransferResult.Status;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Proxy side of {@link BackendTransferMessage}: runs the transfers a backend asks for. Only pass in
 * messages that came from a backend connection, never those of a client.
 */
public final class BackendTransferHandler {

    private final Supplier<GroupTransfers> transfers;
    private final GroupTransfers.Bridge bridge;

    public BackendTransferHandler(Supplier<GroupTransfers> transfers, GroupTransfers.Bridge bridge) {
        this.transfers = transfers;
        this.bridge = bridge;
    }

    /**
     * Run a request. A backend may only move players who are on it; all others are left alone.
     *
     * @param message    raw plugin message
     * @param fromServer proxy name of the backend that sent it
     * @param reply      sends a message back to that backend
     */
    public void handle(byte[] message, String fromServer, Consumer<byte[]> reply) {
        BackendTransferMessage.Request request = BackendTransferMessage.decodeRequest(message);
        GroupTransfers groupTransfers = transfers.get();
        if (request == null || groupTransfers == null) {
            return;
        }
        List<UUID> allowed = new ArrayList<UUID>();
        for (UUID player : request.players) {
            if (ConnectionTactics.sameServer(bridge.currentServer(player), fromServer)) {
                allowed.add(player);
            }
        }
        CompletableFuture<GroupTransferResult> result = request.kind == BackendTransferMessage.Kind.GROUP
                ? groupTransfers.transferTogether(allowed, request.target)
                : groupTransfers.connectTogether(allowed, request.target);
        result.thenAccept(done -> reply.accept(BackendTransferMessage.encode(
                new BackendTransferMessage.Response(request.id, withRefused(done, request.players)))));
    }

    private static GroupTransferResult withRefused(GroupTransferResult result, List<UUID> requested) {
        Map<UUID, PlayerOutcome> players = new LinkedHashMap<UUID, PlayerOutcome>();
        boolean refused = false;
        for (UUID player : requested) {
            PlayerOutcome outcome = result.players().get(player);
            refused |= outcome == null;
            players.put(player, outcome == null ? PlayerOutcome.NOT_MOVED : outcome);
        }
        Status status = refused && result.status() == Status.CONNECTED ? Status.PARTIAL : result.status();
        return new GroupTransferResult(status, result.server(), players);
    }
}
