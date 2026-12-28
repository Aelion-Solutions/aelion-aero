package com.aelion.aero.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.GroupTransferResult;
import com.aelion.aero.common.control.BackendTransferClient;
import com.aelion.aero.common.control.BackendTransferHandler;
import com.aelion.aero.common.control.BackendTransferMessage;
import com.aelion.aero.common.control.GroupTransfers;
import com.aelion.aero.common.control.SlotReservations;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class BackendTransferListenerTest {

    private static final UUID MOVED = UUID.randomUUID();

    private final List<byte[]> requests = new ArrayList<>();
    private final BackendTransferClient backend = new BackendTransferClient(new BackendTransferClient.Bridge() {
        @Override
        public boolean isPlayerHere(UUID playerId) {
            return true;
        }

        @Override
        public boolean send(UUID carrier, byte[] message) {
            return requests.add(message);
        }

        @Override
        public void runLater(long seconds, Runnable task) {
        }
    });
    /** Knows no servers, so every request is answered with NO_CAPACITY. */
    private final GroupTransfers.Bridge bridge = stub(GroupTransfers.Bridge.class, (p, method, args) -> null);
    private final BackendTransferListener listener = new BackendTransferListener(
            new BackendTransferHandler(() -> new GroupTransfers(bridge, new SlotReservations(), null), bridge));
    private final CompletableFuture<GroupTransferResult> result = backend.request(
            BackendTransferMessage.Kind.SERVER, Collections.singletonList(MOVED), "sky-1");
    private final List<byte[]> toLobby = new ArrayList<>();
    private final RegisteredServer lobby = stub(RegisteredServer.class, (p, method, args) -> {
        if ("sendPluginMessage".equals(method.getName())) {
            return toLobby.add((byte[]) args[1]);
        }
        return "getServerInfo".equals(method.getName())
                ? new ServerInfo("lobby-1", InetSocketAddress.createUnresolved("localhost", 25565)) : null;
    });
    private final ServerConnection connection = stub(ServerConnection.class,
            (p, method, args) -> "getServer".equals(method.getName()) ? lobby : null);
    private final Player client = stub(Player.class, (p, method, args) -> null);

    @Test
    void backendGetsAnAnswer() {
        PluginMessageEvent event = new PluginMessageEvent(
                connection, client, BackendTransferListener.CHANNEL, requests.get(0));

        listener.onPluginMessage(event);

        assertFalse(event.getResult().isAllowed());
        backend.onMessage(toLobby.get(0));
        assertEquals(GroupTransferResult.Status.NO_CAPACITY, result.join().status());
    }

    @Test
    void clientMessageIsDropped() {
        PluginMessageEvent event = new PluginMessageEvent(
                client, connection, BackendTransferListener.CHANNEL, requests.get(0));

        listener.onPluginMessage(event);

        assertFalse(event.getResult().isAllowed());
        assertTrue(toLobby.isEmpty());
        assertFalse(result.isDone());
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
