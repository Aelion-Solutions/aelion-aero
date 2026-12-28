package com.aelion.aero.bungee;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.GroupTransferResult;
import com.aelion.aero.common.control.BackendTransferClient;
import com.aelion.aero.common.control.BackendTransferHandler;
import com.aelion.aero.common.control.BackendTransferMessage;
import com.aelion.aero.common.control.GroupTransfers;
import com.aelion.aero.common.control.SlotReservations;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.PluginMessageEvent;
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
    private final List<ProxiedPlayer> lobbyPlayers = new ArrayList<>();
    private final ServerInfo lobby = server("lobby-1", lobbyPlayers);
    private final ServerInfo sky = server("sky-1", new ArrayList<>());

    @Test
    void answerSkipsAPlayerWhoAlreadySwitched() {
        List<byte[]> toSky = new ArrayList<>();
        List<byte[]> toLobby = new ArrayList<>();
        lobbyPlayers.add(player(connection(sky, toSky)));
        lobbyPlayers.add(player(connection(lobby, toLobby)));
        PluginMessageEvent event = new PluginMessageEvent(connection(lobby, new ArrayList<>()),
                player(null), BackendTransferMessage.CHANNEL, requests.get(0));

        listener.onPluginMessage(event);

        assertTrue(event.isCancelled());
        assertTrue(toSky.isEmpty());
        backend.onMessage(toLobby.get(0));
        assertEquals(GroupTransferResult.Status.NO_CAPACITY, result.join().status());
    }

    @Test
    void clientMessageIsDropped() {
        List<byte[]> toLobby = new ArrayList<>();
        ProxiedPlayer client = player(connection(lobby, toLobby));
        lobbyPlayers.add(client);
        PluginMessageEvent event = new PluginMessageEvent(client, connection(lobby, toLobby),
                BackendTransferMessage.CHANNEL, requests.get(0));

        listener.onPluginMessage(event);

        assertTrue(event.isCancelled());
        assertTrue(toLobby.isEmpty());
        assertFalse(result.isDone());
    }

    private static ServerInfo server(String name, List<ProxiedPlayer> players) {
        return stub(ServerInfo.class, (p, method, args) ->
                "getName".equals(method.getName()) ? name
                        : "getPlayers".equals(method.getName()) ? players : null);
    }

    private static Server connection(ServerInfo info, List<byte[]> sent) {
        return stub(Server.class, (p, method, args) -> {
            if ("sendData".equals(method.getName())) {
                sent.add((byte[]) args[1]);
            }
            return "getInfo".equals(method.getName()) ? info : null;
        });
    }

    private static ProxiedPlayer player(Server connection) {
        return stub(ProxiedPlayer.class,
                (p, method, args) -> "getServer".equals(method.getName()) ? connection : null);
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
