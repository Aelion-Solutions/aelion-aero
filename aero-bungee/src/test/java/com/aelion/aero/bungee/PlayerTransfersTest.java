package com.aelion.aero.bungee;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.control.SlotReservations;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.md_5.bungee.api.Callback;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import org.junit.jupiter.api.Test;

class PlayerTransfersTest {

    private final SlotReservations reservations = new SlotReservations();
    private final PlayerTransfers transfers = new PlayerTransfers(null, reservations);
    private final List<Callback<Boolean>> callbacks = new ArrayList<>();
    private final UUID playerId = UUID.randomUUID();
    private final ProxiedPlayer player = stub(ProxiedPlayer.class, (p, method, args) -> {
        if ("getUniqueId".equals(method.getName())) {
            return playerId;
        }
        if ("connect".equals(method.getName())) {
            callbacks.add(callback(args[1]));
        }
        return null;
    });
    private final ServerInfo sky = stub(ServerInfo.class,
            (p, method, args) -> "getName".equals(method.getName()) ? "sky-1" : null);

    @Test
    void tcpConnectAloneIsNotAnArrival() {
        reservations.reserve(playerId, "sky-1");
        CompletableFuture<Boolean> arrived = transfers.send(player, sky);
        callbacks.get(0).done(true, null);
        assertFalse(arrived.isDone());

        transfers.onArrived(playerId, "sky-1");

        assertTrue(arrived.join());
        assertTrue(reservations.counts().isEmpty());
    }

    @Test
    void kickDuringLoginFailsTheTransferAndFreesTheSlot() {
        reservations.reserve(playerId, "sky-1");
        CompletableFuture<Boolean> arrived = transfers.send(player, sky);
        callbacks.get(0).done(true, null);

        transfers.onKicked(playerId, "sky-1");

        assertFalse(arrived.join());
        assertTrue(reservations.counts().isEmpty());
    }

    @Test
    void kickFreesTheSlotOfAnEvacuatedPlayer() {
        reservations.reserve(playerId, "sky-1");

        transfers.onKicked(playerId, "sky-1");

        assertTrue(reservations.counts().isEmpty());
    }

    @Test
    void rejectedDoubleClickDoesNotFreeTheSlotInUse() {
        transfers.connect(player, sky);
        transfers.connect(player, sky);

        callbacks.get(1).done(false, null);

        assertEquals(Collections.singletonMap("sky-1", 1), reservations.counts());
    }

    @SuppressWarnings("unchecked")
    private static Callback<Boolean> callback(Object arg) {
        return (Callback<Boolean>) arg;
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
