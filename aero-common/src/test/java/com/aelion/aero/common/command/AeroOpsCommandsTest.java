package com.aelion.aero.common.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AeroOpsCommandsTest {

    @Test
    void statusCommandRendersDiagnosticsForBackendAndProxy() {
        OpsTestPlatform backend = new OpsTestPlatform(false);
        backend.status = AeroStatusSnapshot.builder()
                .control(true, true, "127.0.0.1:25600")
                .panel("panel.example.com", true, 12L)
                .fleet(1400L, 20L, 17L, 6, 2)
                .performance(19.95, 7.25, 512L, 2048L)
                .players(14, 100)
                .state(true, 8, 0, "INGAME", Boolean.FALSE)
                .build();

        AeroCommandService.execute(new String[] {"status"}, backend);
        String combined = String.join("\n", backend.lines);
        assertTrue(combined.contains("127.0.0.1:25600"));
        assertTrue(combined.contains("listening"));
        assertTrue(combined.contains("panel.example.com"));
        assertTrue(combined.contains("12ms"));
        assertTrue(combined.contains("85.0% (17/20)"));
        assertTrue(combined.contains("1.4s"));
        assertTrue(combined.contains("19.95"));
        assertTrue(combined.contains("7.25ms"));
        assertTrue(combined.contains("512/2048 MB"));
        assertTrue(combined.contains("DRAINING (8s)"));
        assertTrue(combined.contains("INGAME"));
        assertTrue(combined.contains("localJoinable: §ffalse"));
    }

    @Test
    void drainParserHandlesProxyAndBackendForms() {
        DrainCommandArgs.DrainRequest r1 = DrainCommandArgs.parseDrain(
                new String[] {"drain", "lobby-1", "fallback", "15"}, true);
        assertTrue(r1.isValid());
        assertFalse(r1.isCancel());
        assertEquals("lobby-1", r1.target());
        assertFalse(r1.targetIsExplicitGroup());
        assertEquals("fallback", r1.targetGroup());
        assertEquals(15, r1.countdownSeconds());

        DrainCommandArgs.DrainRequest r2 = DrainCommandArgs.parseDrain(
                new String[] {"drain", "group:skywars", "25"}, true);
        assertTrue(r2.isValid());
        assertTrue(r2.targetIsExplicitGroup());
        assertEquals("skywars", r2.target());
        assertNull(r2.targetGroup());
        assertEquals(25, r2.countdownSeconds());

        DrainCommandArgs.DrainRequest r3 = DrainCommandArgs.parseDrain(
                new String[] {"drain", "cancel", "lobby-1"}, true);
        assertTrue(r3.isValid());
        assertTrue(r3.isCancel());
        assertEquals("lobby-1", r3.target());

        DrainCommandArgs.DrainRequest r4 = DrainCommandArgs.parseDrain(
                new String[] {"drain", "lobby-1", "cancel"}, true);
        assertTrue(r4.isValid());
        assertTrue(r4.isCancel());
        assertEquals("lobby-1", r4.target());

        DrainCommandArgs.DrainRequest badCountdown = DrainCommandArgs.parseDrain(
                new String[] {"drain", "lobby-1", "fallback", "abc"}, true);
        assertFalse(badCountdown.isValid());

        DrainCommandArgs.DrainRequest backendCancel = DrainCommandArgs.parseDrain(
                new String[] {"drain", "cancel"}, false);
        assertTrue(backendCancel.isValid());
        assertTrue(backendCancel.isCancel());

        DrainCommandArgs.DrainRequest backendTarget = DrainCommandArgs.parseDrain(
                new String[] {"drain", "lobby", "20"}, false);
        assertTrue(backendTarget.isValid());
        assertEquals("lobby", backendTarget.targetGroup());
        assertEquals(20, backendTarget.countdownSeconds());
    }

    @Test
    void maintenanceParserHandlesProxyAndBackendForms() {
        DrainCommandArgs.MaintenanceRequest m1 = DrainCommandArgs.parseMaintenance(
                new String[] {"maintenance", "on", "group:lobby"}, true);
        assertTrue(m1.isValid());
        assertTrue(m1.enabled());
        assertEquals("lobby", m1.group());

        DrainCommandArgs.MaintenanceRequest m2 = DrainCommandArgs.parseMaintenance(
                new String[] {"maintenance", "off"}, false);
        assertTrue(m2.isValid());
        assertFalse(m2.enabled());
        assertNull(m2.group());

        DrainCommandArgs.MaintenanceRequest backendGroupRejected = DrainCommandArgs.parseMaintenance(
                new String[] {"maintenance", "on", "lobby"}, false);
        assertFalse(backendGroupRejected.isValid());
    }

    @Test
    void permissionBoundariesForSendAndDrain() {
        OpsTestPlatform sendOnly = new OpsTestPlatform(true);
        sendOnly.permissions.clear();
        sendOnly.permissions.add(Permissions.SEND);

        AeroCommandService.execute(new String[] {"send", "all", "lobby-1"}, sendOnly);
        assertTrue(sendOnly.asyncRan.get());
        assertTrue(sendOnly.lines.stream().anyMatch(l -> l.contains("Sent")));

        sendOnly.lines.clear();
        sendOnly.asyncRan.set(false);
        AeroCommandService.execute(new String[] {"drain", "lobby-1"}, sendOnly);
        assertFalse(sendOnly.asyncRan.get());
        assertTrue(sendOnly.lines.stream().anyMatch(l -> l.contains("permission")));

        OpsTestPlatform drainOnly = new OpsTestPlatform(true);
        drainOnly.permissions.clear();
        drainOnly.permissions.add(Permissions.DRAIN);

        AeroCommandService.execute(new String[] {"drain", "lobby-1", "fallback", "10"}, drainOnly);
        assertTrue(drainOnly.asyncRan.get());
        assertEquals("lobby-1", drainOnly.lastDrain.get().target());

        drainOnly.lines.clear();
        drainOnly.asyncRan.set(false);
        AeroCommandService.execute(new String[] {"maintenance", "on", "lobby"}, drainOnly);
        assertTrue(drainOnly.asyncRan.get());
        assertTrue(drainOnly.lastMaintenance.get().enabled());
        assertEquals("lobby", drainOnly.lastMaintenance.get().group());

        drainOnly.lines.clear();
        drainOnly.asyncRan.set(false);
        AeroCommandService.execute(new String[] {"send", "all", "lobby-1"}, drainOnly);
        assertFalse(drainOnly.asyncRan.get());
        assertTrue(drainOnly.lines.stream().anyMatch(l -> l.contains("permission")));
    }

    @Test
    void liveTabCompletionSuggestsSubcommandsServersGroupsAndPlayers() {
        OpsTestPlatform proxy = new OpsTestPlatform(true);
        proxy.servers = Arrays.asList("lobby-1", "lobby-2", "sky-1");
        proxy.groups = Arrays.asList("lobby", "skywars");
        List<String> players = Arrays.asList("Alex", "Steve");

        // Root subcommands include status, send, drain, maintenance
        List<String> roots = AeroCommandService.tabComplete(new String[] {""}, proxy, players);
        assertTrue(roots.containsAll(Arrays.asList("status", "send", "drain", "maintenance", "transfer")));

        // /ae transfer <player> <server=...|group=...>
        List<String> transferPlayers = AeroCommandService.tabComplete(new String[] {"transfer", "st"}, proxy, players);
        assertEquals(Collections.singletonList("Steve"), transferPlayers);

        List<String> transferTargets = AeroCommandService.tabComplete(
                new String[] {"transfer", "Steve", "group="}, proxy, players);
        assertEquals(Arrays.asList("group=lobby", "group=skywars"), transferTargets);

        List<String> transferColonServers = AeroCommandService.tabComplete(
                new String[] {"transfer", "Steve", "server:lo"}, proxy, players);
        assertEquals(Arrays.asList("server:lobby-1", "server:lobby-2"), transferColonServers);

        // /ae send <source> <target>
        List<String> sendSources = AeroCommandService.tabComplete(new String[] {"send", ""}, proxy, players);
        assertTrue(sendSources.contains("all"));
        assertTrue(sendSources.contains("server:lobby-1"));
        assertTrue(sendSources.contains("group:skywars"));

        List<String> sendTargets = AeroCommandService.tabComplete(new String[] {"send", "all", "group:"}, proxy, players);
        assertEquals(Arrays.asList("group:lobby", "group:skywars"), sendTargets);

        List<String> sendBareTargets = AeroCommandService.tabComplete(new String[] {"send", "all", "lo"}, proxy, players);
        assertTrue(sendBareTargets.contains("lobby-1"));
        assertTrue(sendBareTargets.contains("lobby"));

        // /ae drain <server|group> [targetGroup] [countdownSec]
        List<String> drainArg1 = AeroCommandService.tabComplete(new String[] {"drain", ""}, proxy, players);
        assertTrue(drainArg1.contains("cancel"));
        assertTrue(drainArg1.contains("lobby-1"));
        assertTrue(drainArg1.contains("group:skywars"));

        List<String> drainArg2 = AeroCommandService.tabComplete(new String[] {"drain", "sky-1", "lo"}, proxy, players);
        assertTrue(drainArg2.contains("lobby"));

        List<String> drainArg3 = AeroCommandService.tabComplete(
                new String[] {"drain", "sky-1", "lobby", "1"}, proxy, players);
        assertTrue(drainArg3.contains("10"));
        assertTrue(drainArg3.contains("15"));

        // /ae maintenance <on|off> [group]
        List<String> maintMode = AeroCommandService.tabComplete(new String[] {"maintenance", ""}, proxy, players);
        assertEquals(Arrays.asList("on", "off"), maintMode);

        List<String> maintGroup = AeroCommandService.tabComplete(new String[] {"maintenance", "on", "sky"}, proxy, players);
        assertEquals(Collections.singletonList("skywars"), maintGroup);

        // /ae broadcast <chat|title|actionbar>
        assertTrue(roots.contains("broadcast"));
        assertTrue(roots.contains("queue"));
        List<String> broadcastTypes = AeroCommandService.tabComplete(new String[] {"broadcast", ""}, proxy, players);
        assertEquals(Arrays.asList("chat", "title", "actionbar"), broadcastTypes);

        List<String> queueActions = AeroCommandService.tabComplete(new String[] {"queue", ""}, proxy, players);
        assertEquals(Arrays.asList("leave", "status"), queueActions);
    }

    @Test
    void broadcastCommandEnforcesPermissionAndParsesTitleSubtitle() {
        OpsTestPlatform infoOnly = new OpsTestPlatform(false);
        infoOnly.permissions.clear();
        infoOnly.permissions.add(Permissions.INFO);
        AeroCommandService.execute(new String[] {"broadcast", "chat", "Hello"}, infoOnly);
        assertTrue(infoOnly.lines.stream().anyMatch(l -> l.contains("permission")));
        assertNull(infoOnly.lastBroadcast.get());

        OpsTestPlatform broadcaster = new OpsTestPlatform(true);
        broadcaster.permissions.clear();
        broadcaster.permissions.add(Permissions.BROADCAST);
        AeroCommandService.execute(
                new String[] {"broadcast", "title", "<gold>Restarting", "soon|<yellow>Save", "items"},
                broadcaster);
        ControlBroadcastRequest captured = broadcaster.lastBroadcast.get();
        assertEquals(ControlBroadcastRequest.Type.TITLE, captured.resolvedType());
        assertEquals("<gold>Restarting soon", captured.getMessage());
        assertEquals("<yellow>Save items", captured.getSubtitle());
        assertTrue(broadcaster.lines.stream().anyMatch(l -> l.contains("Broadcast")));
    }

    @Test
    void queueCommandAllowsQueuedNonAdminPlayerToLeaveOnProxy() {
        OpsTestPlatform queuedPlayer = new OpsTestPlatform(true);
        queuedPlayer.permissions.clear();
        queuedPlayer.senderUuid = UUID.randomUUID();
        queuedPlayer.senderQueued = true;

        List<String> roots = AeroCommandService.tabComplete(new String[] {""}, queuedPlayer, Collections.emptyList());
        assertEquals(Collections.singletonList("queue"), roots);

        AeroCommandService.execute(new String[] {"queue", "leave"}, queuedPlayer);
        assertTrue(queuedPlayer.lines.stream().anyMatch(l -> l.contains("Left join queue")));

        // Rejected on backend
        OpsTestPlatform backend = new OpsTestPlatform(false);
        AeroCommandService.execute(new String[] {"queue", "leave"}, backend);
        assertTrue(backend.lines.stream().anyMatch(l -> l.contains("proxy")));
    }

    private static final class OpsTestPlatform implements AeroCommandService.Platform {
        private final boolean proxy;
        private final List<String> lines = new ArrayList<>();
        private final Set<String> permissions = new HashSet<>(Arrays.asList(
                Permissions.INFO, Permissions.ADMIN, Permissions.CREATE,
                Permissions.SEND, Permissions.DRAIN, Permissions.BROADCAST));
        private final AtomicBoolean asyncRan = new AtomicBoolean(false);
        private final AtomicReference<DrainCommandArgs.DrainRequest> lastDrain = new AtomicReference<>();
        private final AtomicReference<DrainCommandArgs.MaintenanceRequest> lastMaintenance = new AtomicReference<>();
        private final AtomicReference<ControlBroadcastRequest> lastBroadcast = new AtomicReference<>();
        private List<String> servers = Collections.emptyList();
        private List<String> groups = Collections.emptyList();
        private AeroStatusSnapshot status;
        private UUID senderUuid;
        private boolean senderQueued;

        private OpsTestPlatform(boolean proxy) {
            this.proxy = proxy;
        }

        @Override
        public void send(String legacyLine) {
            lines.add(legacyLine);
        }

        @Override
        public void sendAll(List<String> legacyLines) {
            lines.addAll(legacyLines);
        }

        @Override
        public boolean hasPermission(String permission) {
            return permissions.contains(permission);
        }

        @Override
        public void runAsync(Runnable task) {
            asyncRan.set(true);
            task.run();
        }

        @Override
        public void runSync(Runnable task) {
            task.run();
        }

        @Override
        public AeroConfig config() {
            return new AeroConfig("", "", "", AeroConfig.ControlConfig.disabled());
        }

        @Override
        public void reloadConfig() {
        }

        @Override
        public boolean isProxy() {
            return proxy;
        }

        @Override
        public AeroStatusSnapshot statusSnapshot() {
            return status == null ? AeroCommandService.Platform.super.statusSnapshot() : status;
        }

        @Override
        public List<String> liveServerNames() {
            return servers;
        }

        @Override
        public List<String> liveGroupNames() {
            return groups;
        }

        @Override
        public AeroCommandService.ActionResult sendPlayers(String sourceSelector, String targetSelector) {
            return AeroCommandService.ActionResult.ok("Sent 3 player(s) -> " + targetSelector);
        }

        @Override
        public AeroCommandService.ActionResult drainTarget(DrainCommandArgs.DrainRequest request) {
            lastDrain.set(request);
            return AeroCommandService.ActionResult.ok("Draining " + request.target());
        }

        @Override
        public AeroCommandService.ActionResult setMaintenance(DrainCommandArgs.MaintenanceRequest request) {
            lastMaintenance.set(request);
            return AeroCommandService.ActionResult.ok("Maintenance " + (request.enabled() ? "ON" : "OFF"));
        }

        @Override
        public AeroCommandService.ActionResult broadcast(ControlBroadcastRequest request) {
            lastBroadcast.set(request);
            return AeroCommandService.ActionResult.ok("Broadcast sent to 2 player(s).");
        }

        @Override
        public UUID senderId() {
            return senderUuid;
        }

        @Override
        public boolean isSenderQueued() {
            return senderQueued;
        }

        @Override
        public AeroCommandService.ActionResult leaveQueue() {
            senderQueued = false;
            return AeroCommandService.ActionResult.ok("Left join queue for skywars.");
        }

        @Override
        public AeroCommandService.ActionResult queueStatus() {
            return AeroCommandService.ActionResult.ok("Queued for skywars (#1).");
        }
    }
}
