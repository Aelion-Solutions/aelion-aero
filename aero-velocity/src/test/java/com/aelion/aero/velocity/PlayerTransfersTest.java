package com.aelion.aero.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.common.control.BackendEntry;
import com.aelion.aero.common.control.BackendRegistry;
import com.aelion.aero.common.control.ProxyBackendRole;
import com.aelion.aero.common.control.SlotReservations;
import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class PlayerTransfersTest {

    private final SlotReservations reservations = new SlotReservations();
    private final Map<String, RegisteredServer> servers = new HashMap<>();
    private final Map<UUID, CompletableFuture<Boolean>> connections = new HashMap<>();
    private BackendRegistryService registry;
    private PlayerTransfers transfers;

    @BeforeEach
    void registerOneSlotServer() {
        ProxyServer proxy = stub(ProxyServer.class, (p, method, args) -> switch (method.getName()) {
            case "getAllServers" -> servers.values();
            case "getServer" -> Optional.ofNullable(servers.get((String) args[0]));
            case "registerServer" -> {
                ServerInfo info = (ServerInfo) args[0];
                RegisteredServer server = stubServer(info);
                servers.put(info.getName(), server);
                yield server;
            }
            default -> null;
        });
        registry = new BackendRegistryService(proxy, LoggerFactory.getLogger("test"), reservations);
        BackendEntry sky = new BackendEntry("sky-1", "127.0.0.1:25565", ProxyBackendRole.BACKEND);
        sky.setGroupId("skywars");
        sky.setMaxPlayers(1);
        registry.apply(new BackendRegistry(Collections.singletonList(sky)));
        transfers = new PlayerTransfers(registry, reservations, () -> null);
    }

    @Test
    void secondPlayerCannotCountOnASlotThatIsStillBeingFilled() {
        Player anna = stubPlayer();
        Player ben = stubPlayer();

        assertTrue(transfers.connectToGroup(anna, "skywars", Collections.emptyList()));
        assertFalse(transfers.connectToGroup(ben, "skywars", Collections.emptyList()));

        assertEquals(Collections.singleton(anna.getUniqueId()), connections.keySet());
        assertTrue(registry.servesGroup("skywars", Collections.emptyList()));
    }

    @Test
    void failedConnectionFreesTheSlotForTheNextPlayer() {
        Player anna = stubPlayer();
        Player ben = stubPlayer();
        transfers.connectToGroup(anna, "skywars", Collections.emptyList());

        connections.get(anna.getUniqueId()).complete(false);

        assertTrue(transfers.connectToGroup(ben, "skywars", Collections.emptyList()));
    }

    @Test
    void directTransferToAServerIsCountedToo() {
        Player anna = stubPlayer();
        transfers.connect(anna, servers.get("sky-1"));

        assertFalse(transfers.connectToGroup(stubPlayer(), "skywars", Collections.emptyList()));
    }

    @Test
    void rejectedDoubleClickDoesNotFreeTheSlotInUse() {
        Player anna = stubPlayer();
        transfers.connectToGroup(anna, "skywars", Collections.emptyList());
        transfers.connectToGroup(anna, "skywars", Collections.emptyList());

        connections.get(anna.getUniqueId()).complete(false);

        assertFalse(transfers.connectToGroup(stubPlayer(), "skywars", Collections.emptyList()));
    }

    @Test
    void serverThatWasFullAtTheLastPushIsUsedAgainOnceThePanelReportsRoom() {
        pushAsNotJoinable(1);
        assertFalse(transfers.connectToGroup(stubPlayer(), "skywars", Collections.emptyList()));

        assertTrue(transfers.connectToGroup(stubPlayer(), "skywars", polledAsJoinable()));
        assertFalse(transfers.connectToGroup(stubPlayer(), "skywars", polledAsJoinable()),
                "held slots still count");
    }

    @Test
    void stoppingServerStaysClosedWhileThePolledSnapshotIsStillOld() {
        pushAsNotJoinable(0);

        assertFalse(transfers.connectToGroup(stubPlayer(), "skywars", polledAsJoinable()));
    }

    private void pushAsNotJoinable(int players) {
        BackendEntry sky = new BackendEntry("sky-1", "127.0.0.1:25565", ProxyBackendRole.BACKEND);
        sky.setGroupId("skywars");
        sky.setMaxPlayers(1);
        sky.setCurrentPlayers(players);
        sky.setJoinable(false);
        registry.apply(new BackendRegistry(Collections.singletonList(sky)));
    }

    private static List<FleetGroupSnapshot> polledAsJoinable() {
        return Collections.singletonList(new FleetGroupSnapshot(
                "skywars", "SkyWars", "running", 0, 1, 1, "running",
                Collections.singletonList(new FleetServerSnapshot(
                        "id", "sky-1", "running", "paper", "running", 0, 1,
                        "skywars", "SkyWars", true, "sky-1"))));
    }

    private Player stubPlayer() {
        UUID id = UUID.randomUUID();
        return stub(Player.class, (p, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> id;
            case "createConnectionRequest" -> stub(ConnectionRequestBuilder.class, (r, call, callArgs) -> {
                CompletableFuture<Boolean> result = new CompletableFuture<>();
                connections.put(id, result);
                return result;
            });
            default -> null;
        });
    }

    private static RegisteredServer stubServer(ServerInfo info) {
        return stub(RegisteredServer.class, (p, method, args) -> switch (method.getName()) {
            case "getServerInfo" -> info;
            case "getPlayersConnected" -> Collections.emptyList();
            default -> null;
        });
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
