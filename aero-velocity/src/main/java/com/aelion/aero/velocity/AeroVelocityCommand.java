package com.aelion.aero.velocity;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.common.AeroConstants;
import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.command.AeroCommandService;
import com.aelion.aero.common.command.AeroStatusSnapshot;
import com.aelion.aero.common.command.DrainCommandArgs;
import com.aelion.aero.common.command.MassTransferPlanner;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.BackendEntry;
import com.aelion.aero.common.control.ConnectionTactics;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.control.ControlBroadcastResponse;
import com.aelion.aero.common.control.ControlDrainRequest;
import com.aelion.aero.common.control.ControlDrainResponse;
import com.aelion.aero.common.control.ControlTransferRequest;
import com.aelion.aero.common.control.ControlTransferResolver;
import com.aelion.aero.common.control.JoinQueueService;
import com.aelion.aero.common.fleet.FleetNotifyService;
import com.aelion.aero.common.fleet.FleetSnapshotCache;
import com.aelion.aero.common.fleet.LocalServerState;
import com.aelion.aero.common.module.ModuleReport;
import com.aelion.aero.common.util.Strings;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

final class AeroVelocityCommand implements SimpleCommand {

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacySection();

    private final AeroVelocityPlugin plugin;
    private final ConnectionTactics.RoundRobinState sendRoundRobin = new ConnectionTactics.RoundRobinState();

    AeroVelocityCommand(AeroVelocityPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        AeroCommandService.execute(invocation.arguments(), new VelocityPlatform(invocation));
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        VelocityPlatform platform = new VelocityPlatform(invocation);
        if (!Permissions.allowsAny(platform::hasPermission) && !platform.isSenderQueued()) {
            return List.of();
        }
        List<String> names = plugin.proxy().getAllPlayers().stream()
                .map(Player::getUsername)
                .collect(Collectors.toList());
        return AeroCommandService.tabComplete(invocation.arguments(), platform, names);
    }

    @Override
    public CompletableFuture<List<String>> suggestAsync(Invocation invocation) {
        return CompletableFuture.completedFuture(suggest(invocation));
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        if (Permissions.allowsAny(invocation.source()::hasPermission)) {
            return true;
        }
        if (invocation.source() instanceof Player) {
            JoinQueueService queue = plugin.joinQueueService();
            return queue != null && queue.isQueued(((Player) invocation.source()).getUniqueId());
        }
        return false;
    }

    static void register(AeroVelocityPlugin plugin) {
        var meta = plugin.proxy().getCommandManager().metaBuilder(AeroConstants.COMMAND_PROXY_PRIMARY)
                .aliases(AeroConstants.COMMAND_PROXY_ALIAS)
                .plugin(plugin)
                .build();
        plugin.proxy().getCommandManager().register(meta, new AeroVelocityCommand(plugin));
    }

    private final class VelocityPlatform implements AeroCommandService.Platform {
        private final Invocation invocation;

        private VelocityPlatform(Invocation invocation) {
            this.invocation = invocation;
        }

        @Override
        public void send(String legacyLine) {
            invocation.source().sendMessage(LEGACY.deserialize(legacyLine));
        }

        @Override
        public void sendAll(List<String> legacyLines) {
            for (String line : legacyLines) {
                send(line);
            }
        }

        @Override
        public boolean hasPermission(String permission) {
            return invocation.source().hasPermission(permission);
        }

        @Override
        public void runAsync(Runnable task) {
            plugin.proxy().getScheduler().buildTask(plugin, task).schedule();
        }

        @Override
        public void runSync(Runnable task) {
            task.run();
        }

        @Override
        public AeroConfig config() {
            return plugin.aeroConfig();
        }

        @Override
        public void reloadConfig() throws Exception {
            plugin.reloadAeroConfig();
        }

        @Override
        public PanelClient panelClient() {
            return plugin.panelClient();
        }

        @Override
        public boolean isProxy() {
            return true;
        }

        @Override
        public List<BackendEntry> backendsSnapshot() {
            BackendRegistryService registry = plugin.registryService();
            if (registry == null) {
                return List.of();
            }
            return registry.snapshot().validBackends();
        }

        @Override
        public boolean kickPlayer(String playerName, String message) {
            if (Strings.isBlank(playerName)) {
                return false;
            }
            Optional<Player> player = plugin.proxy().getPlayer(playerName.trim());
            if (!player.isPresent()) {
                return false;
            }
            String sanitized = Strings.isBlank(message) ? "" : Strings.sanitizeMessage(message, 512, false);
            String reason = Strings.isBlank(sanitized) ? "Kicked by Aelion Aero." : sanitized;
            player.get().disconnect(Component.text(reason));
            return true;
        }

        @Override
        public boolean transferPlayer(String playerName, String serverKey, String groupKey) {
            if (Strings.isBlank(playerName)) {
                return false;
            }
            Optional<Player> player = plugin.proxy().getPlayer(playerName.trim());
            if (!player.isPresent()) {
                return false;
            }
            BackendRegistryService registry = plugin.registryService();
            VelocityFleetService fleet = plugin.velocityFleetService();
            List<FleetGroupSnapshot> fleetGroups = fleet == null
                    ? Collections.emptyList()
                    : fleet.cache().listGroups();
            // Fast path: resolve by cached registry group metadata without hitting Panel HTTP.
            if (Strings.isNotBlank(groupKey) && registry != null) {
                if (plugin.transfers().connectToGroup(player.get(), groupKey, fleetGroups)) {
                    return true;
                }
            }
            ControlTransferRequest req = new ControlTransferRequest();
            req.setUuid(player.get().getUniqueId().toString());
            if (Strings.isNotBlank(serverKey)) {
                req.setServerId(serverKey);
                req.setServerName(serverKey);
            }
            if (Strings.isNotBlank(groupKey)) {
                req.setGroupId(groupKey);
                req.setGroupName(groupKey);
            }
            List<String> registryNames = new ArrayList<>();
            if (registry != null) {
                for (BackendEntry entry : registry.snapshot().getBackends()) {
                    if (entry != null && Strings.isNotBlank(entry.getName())) {
                        registryNames.add(entry.getName());
                    }
                }
            }
            ControlTransferResolver.Result resolved = ControlTransferResolver.resolve(
                    req,
                    plugin.aeroConfig(),
                    fleet == null ? Collections.emptyList() : fleet.cache().listServers(),
                    fleetGroups,
                    registryNames,
                    plugin.panelClient());
            // The panel snapshot does not know about held slots, so a full group goes to the queue.
            boolean groupFull = Strings.isBlank(serverKey) && Strings.isNotBlank(groupKey)
                    && registry != null && registry.servesGroup(groupKey, fleetGroups);
            if (resolved.isOk() && !groupFull) {
                Optional<RegisteredServer> target = plugin.proxy().getServer(resolved.proxyServerName());
                if (target.isPresent()) {
                    plugin.transfers().connect(player.get(), target.get());
                    return true;
                }
            }
            if (Strings.isNotBlank(groupKey) && Strings.isBlank(serverKey)) {
                JoinQueueService queue = plugin.joinQueueService();
                if (queue != null && queue.isEnabled()) {
                    JoinQueueService.EnqueueResult queued = queue.enqueue(player.get().getUniqueId(), groupKey);
                    return queued.isAccepted();
                }
            }
            return false;
        }

        @Override
        public List<String> onlinePlayerNames() {
            return plugin.proxy().getAllPlayers().stream()
                    .map(Player::getUsername)
                    .collect(Collectors.toList());
        }

        @Override
        public UUID senderId() {
            if (invocation.source() instanceof Player) {
                return ((Player) invocation.source()).getUniqueId();
            }
            return null;
        }

        @Override
        public boolean supportsNotify() {
            return plugin.notifyService() != null;
        }

        @Override
        public boolean isNotifyEnabled() {
            FleetNotifyService notify = plugin.notifyService();
            UUID id = senderId();
            return notify != null && id != null && notify.isEnabled(id);
        }

        @Override
        public boolean setNotifyEnabled(boolean enabled) {
            FleetNotifyService notify = plugin.notifyService();
            UUID id = senderId();
            if (notify == null || id == null) {
                throw new UnsupportedOperationException("notify");
            }
            return notify.setEnabled(id, enabled);
        }

        @Override
        public ModuleReport modules() {
            return plugin.moduleReport();
        }

        @Override
        public AeroCommandService.ActionResult reloadModule(String id) {
            return plugin.reloadModule(id);
        }

        @Override
        public AeroStatusSnapshot statusSnapshot() {
            AeroConfig cfg = plugin.aeroConfig();
            AeroConfig.ControlConfig ctrl = cfg == null ? AeroConfig.ControlConfig.disabled() : cfg.control();
            ControlHttpServer ctrlSrv = plugin.controlHttpServer();
            boolean listening = ctrlSrv != null && ctrlSrv.isListening();
            String bindAddr = ctrlSrv != null && Strings.isNotBlank(ctrlSrv.bindAddress())
                    ? ctrlSrv.bindAddress()
                    : (ctrl.bind() + ":" + ctrl.port());

            VelocityFleetService fleet = plugin.velocityFleetService();
            FleetSnapshotCache cache = fleet == null ? null : fleet.cache();
            PanelHttp http = plugin.currentPanelHttp();
            long rtt = http != null ? http.lastRttMillis() : -1L;
            if (rtt < 0L && cache != null) {
                rtt = cache.lastRttMillis();
            }
            long cacheAge = -1L;
            long totalPolls = 0L;
            long etagHits = 0L;
            if (cache != null) {
                long fetched = cache.lastFetchedAtMs();
                if (fetched > 0L) {
                    cacheAge = Math.max(0L, System.currentTimeMillis() - fetched);
                }
                totalPolls = cache.totalConditionalRequests();
                etagHits = cache.etagNotModifiedCount();
            }

            BackendRegistryService registry = plugin.registryService();
            int backendCount = plugin.proxy().getAllServers().size();
            int groupCount = liveGroupNames().size();

            Runtime rt = Runtime.getRuntime();
            long usedMb = Math.max(0L, (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L));
            long maxMb = Math.max(0L, rt.maxMemory() / (1024L * 1024L));

            LocalServerState state = plugin.localState();
            return AeroStatusSnapshot.builder()
                    .control(ctrl.enabled(), listening, bindAddr)
                    .panel(cfg == null ? "" : cfg.panelHostForDisplay(),
                            cfg != null && cfg.isPanelConfigured(),
                            rtt)
                    .fleet(cacheAge, totalPolls, etagHits, backendCount, groupCount)
                    .performance(null, null, Long.valueOf(usedMb), Long.valueOf(maxMb))
                    .players(plugin.proxy().getPlayerCount(), plugin.proxy().getConfiguration().getShowMaxPlayers())
                    .state(
                            registry != null && registry.isProxyDraining(),
                            ctrlSrv == null ? 0 : ctrlSrv.proxyDrainRemainingSeconds(),
                            registry == null ? 0 : registry.drainingBackendsCount(),
                            state == null ? null : state.customState(),
                            state == null ? null : state.localJoinable())
                    .build();
        }

        @Override
        public List<String> liveServerNames() {
            Set<String> names = new LinkedHashSet<>();
            for (RegisteredServer server : plugin.proxy().getAllServers()) {
                String n = server.getServerInfo().getName();
                if (Strings.isNotBlank(n)) {
                    names.add(n.trim());
                }
            }
            VelocityFleetService fleet = plugin.velocityFleetService();
            if (fleet != null) {
                for (FleetServerSnapshot server : fleet.cache().listServers()) {
                    if (server != null) {
                        String n = Strings.isNotBlank(server.proxyName()) ? server.proxyName() : server.name();
                        if (Strings.isNotBlank(n)) {
                            names.add(n.trim());
                        }
                    }
                }
            }
            return new ArrayList<>(names);
        }

        @Override
        public List<String> liveGroupNames() {
            Set<String> groups = new LinkedHashSet<>();
            VelocityFleetService fleet = plugin.velocityFleetService();
            if (fleet != null) {
                for (FleetGroupSnapshot group : fleet.cache().listGroups()) {
                    if (group != null) {
                        String n = Strings.isNotBlank(group.name()) ? group.name() : group.id();
                        if (Strings.isNotBlank(n)) {
                            groups.add(n.trim());
                        }
                    }
                }
            }
            BackendRegistryService registry = plugin.registryService();
            if (registry != null) {
                for (BackendEntry entry : registry.snapshot().validBackends()) {
                    if (entry != null && Strings.isNotBlank(entry.getGroupId())) {
                        groups.add(entry.getGroupId().trim());
                    }
                }
            }
            return new ArrayList<>(groups);
        }

        @Override
        public AeroCommandService.ActionResult sendPlayers(String sourceSelector, String targetSelector) {
            BackendRegistryService registry = plugin.registryService();
            if (registry == null) {
                return AeroCommandService.ActionResult.error("Backend registry unavailable.");
            }
            List<MassTransferPlanner.PlayerLocation> online = new ArrayList<>();
            for (Player p : plugin.proxy().getAllPlayers()) {
                String current = p.getCurrentServer()
                        .map(conn -> conn.getServerInfo().getName())
                        .orElse("");
                online.add(new MassTransferPlanner.PlayerLocation(p.getUniqueId(), p.getUsername(), current));
            }
            if (online.isEmpty()) {
                return AeroCommandService.ActionResult.ok("No online players to transfer.");
            }

            List<ConnectionTactics.Candidate> candidates = registry.registeredCandidates();
            VelocityFleetService fleet = plugin.velocityFleetService();
            List<FleetGroupSnapshot> groups = fleet == null
                    ? Collections.emptyList()
                    : fleet.cache().listGroups();

            MassTransferPlanner.Plan plan = MassTransferPlanner.plan(
                    sourceSelector, targetSelector, online, candidates, groups, sendRoundRobin);
            if (!plan.isOk()) {
                return AeroCommandService.ActionResult.error(plan.error());
            }

            int transferred = 0;
            int failed = 0;
            for (MassTransferPlanner.Assignment a : plan.assignments()) {
                Optional<Player> player = plugin.proxy().getPlayer(a.playerId());
                Optional<RegisteredServer> dest = plugin.proxy().getServer(a.targetServer());
                if (dest.isEmpty()) {
                    dest = plugin.proxy().getServer(BackendRegistryService.sanitizeName(a.targetServer()));
                }
                if (player.isPresent() && dest.isPresent()) {
                    plugin.transfers().connect(player.get(), dest.get());
                    transferred++;
                } else {
                    failed++;
                }
            }
            return AeroCommandService.ActionResult.ok(formatSendSummary(
                    transferred, plan.skippedAlreadyOnTarget(), plan.skippedNoCapacity(), failed, plan.targetLabel()));
        }

        @Override
        public AeroCommandService.ActionResult drainTarget(DrainCommandArgs.DrainRequest request) {
            ControlHttpServer ctrlSrv = plugin.controlHttpServer();
            BackendRegistryService registry = plugin.registryService();
            if (ctrlSrv == null || registry == null) {
                return AeroCommandService.ActionResult.error("Drain control unavailable.");
            }
            String target = request.target();
            if (!request.targetIsExplicitGroup()
                    && ("self".equalsIgnoreCase(target) || "proxy".equalsIgnoreCase(target))) {
                ControlDrainRequest req = new ControlDrainRequest();
                req.setCancel(request.isCancel());
                req.setCountdownSeconds(Integer.valueOf(request.countdownSeconds()));
                req.setTargetGroup(request.targetGroup());
                req.setReason(request.isCancel() ? "operator cancel" : "operator command");
                ControlDrainResponse resp = ctrlSrv.executeDrainRequest(req, Collections.emptySet());
                return request.isCancel()
                        ? AeroCommandService.ActionResult.ok("Proxy drain cancelled.")
                        : AeroCommandService.ActionResult.ok(
                                "Proxy drain active (countdown=" + resp.getCountdownSeconds()
                                        + "s, players=" + resp.getRemainingPlayers() + ").");
            }

            if (!request.targetIsExplicitGroup()) {
                String sanitized = BackendRegistryService.sanitizeName(target);
                if (plugin.proxy().getServer(sanitized).isPresent()) {
                    ControlDrainRequest req = new ControlDrainRequest();
                    req.setServer(sanitized);
                    req.setCancel(request.isCancel());
                    req.setCountdownSeconds(Integer.valueOf(request.countdownSeconds()));
                    req.setTargetGroup(request.targetGroup());
                    req.setReason(request.isCancel() ? "operator cancel" : "operator command");
                    ControlDrainResponse resp = ctrlSrv.executeDrainRequest(req, Collections.emptySet());
                    if (resp == null) {
                        return AeroCommandService.ActionResult.error("Backend not registered: " + target);
                    }
                    return request.isCancel()
                            ? AeroCommandService.ActionResult.ok("Cancelled drain on backend §f" + sanitized + "§a.")
                            : AeroCommandService.ActionResult.ok(
                                    "Draining backend §f" + sanitized + "§a (countdown="
                                            + resp.getCountdownSeconds() + "s, players="
                                            + resp.getRemainingPlayers() + ").");
                }
            }

            // Treat target as group.
            VelocityFleetService fleet = plugin.velocityFleetService();
            List<FleetGroupSnapshot> groups = fleet == null
                    ? Collections.emptyList()
                    : fleet.cache().listGroups();
            Set<String> members = MassTransferPlanner.serverNamesInGroup(
                    target, registry.registeredCandidates(), groups);
            List<String> registeredMembers = new ArrayList<>();
            for (String member : members) {
                if (plugin.proxy().getServer(member).isPresent()) {
                    registeredMembers.add(member);
                }
            }
            if (registeredMembers.isEmpty()) {
                return AeroCommandService.ActionResult.error("No registered server or group matched: " + target);
            }
            int affectedPlayers = 0;
            for (String member : registeredMembers) {
                ControlDrainRequest req = new ControlDrainRequest();
                req.setServer(member);
                req.setCancel(request.isCancel());
                req.setCountdownSeconds(Integer.valueOf(request.countdownSeconds()));
                req.setTargetGroup(request.targetGroup());
                req.setReason(request.isCancel() ? "operator cancel" : "operator group drain");
                ControlDrainResponse resp = ctrlSrv.executeDrainRequest(req, members);
                if (resp != null) {
                    affectedPlayers += resp.getRemainingPlayers();
                }
            }
            return request.isCancel()
                    ? AeroCommandService.ActionResult.ok(
                            "Cancelled drain on group §f" + target + "§a (" + registeredMembers.size() + " backend(s)).")
                    : AeroCommandService.ActionResult.ok(
                            "Draining group §f" + target + "§a (" + registeredMembers.size()
                                    + " backend(s), countdown=" + request.countdownSeconds()
                                    + "s, players=" + affectedPlayers + ").");
        }

        @Override
        public AeroCommandService.ActionResult setMaintenance(DrainCommandArgs.MaintenanceRequest request) {
            BackendRegistryService registry = plugin.registryService();
            if (registry == null) {
                return AeroCommandService.ActionResult.error("Backend registry unavailable.");
            }
            if (Strings.isNotBlank(request.group())) {
                VelocityFleetService fleet = plugin.velocityFleetService();
                List<FleetGroupSnapshot> groups = fleet == null
                        ? Collections.emptyList()
                        : fleet.cache().listGroups();
                Set<String> members = MassTransferPlanner.serverNamesInGroup(
                        request.group(), registry.registeredCandidates(), groups);
                if (members.isEmpty()) {
                    return AeroCommandService.ActionResult.error("No backends found in group: " + request.group());
                }
                for (String member : members) {
                    registry.setBackendDraining(member, request.enabled());
                }
                return AeroCommandService.ActionResult.ok(
                        "Maintenance " + (request.enabled() ? "ON" : "OFF")
                                + " for group §f" + request.group() + "§a ("
                                + members.size() + " backend(s)).");
            }
            registry.setProxyDraining(request.enabled());
            LocalServerState state = plugin.localState();
            if (state != null) {
                if (request.enabled()) {
                    state.setLocalState("MAINTENANCE");
                    state.setLocalJoinable(false);
                } else {
                    state.clearLocalJoinable();
                    if ("MAINTENANCE".equals(state.customState())) {
                        state.clearLocalState();
                    }
                }
            }
            return AeroCommandService.ActionResult.ok(
                    "Proxy maintenance " + (request.enabled() ? "ON" : "OFF") + ".");
        }

        @Override
        public AeroCommandService.ActionResult broadcast(ControlBroadcastRequest request) {
            VelocityBroadcastDispatcher dispatcher = plugin.broadcastDispatcher();
            if (dispatcher == null) {
                return AeroCommandService.ActionResult.error("Broadcast dispatcher unavailable.");
            }
            ControlBroadcastResponse resp = dispatcher.dispatch(request);
            return AeroCommandService.ActionResult.ok(
                    "Broadcast (" + resp.getType() + ") sent to §f"
                            + resp.getDelivered() + "§a player(s).");
        }

        @Override
        public boolean isSenderQueued() {
            UUID id = senderId();
            JoinQueueService queue = plugin.joinQueueService();
            return id != null && queue != null && queue.isQueued(id);
        }

        @Override
        public AeroCommandService.ActionResult leaveQueue() {
            UUID id = senderId();
            JoinQueueService queue = plugin.joinQueueService();
            if (id == null || queue == null) {
                return AeroCommandService.ActionResult.error("Join queue unavailable.");
            }
            String removedGroup = queue.removePlayer(id, JoinQueueService.RemovalReason.LEAVE_COMMAND);
            if (removedGroup == null) {
                return AeroCommandService.ActionResult.error("You are not currently in a join queue.");
            }
            return AeroCommandService.ActionResult.ok("Left join queue for §f" + removedGroup + "§a.");
        }

        @Override
        public AeroCommandService.ActionResult queueStatus() {
            JoinQueueService queue = plugin.joinQueueService();
            if (queue == null) {
                return AeroCommandService.ActionResult.error("Join queue unavailable.");
            }
            UUID id = senderId();
            JoinQueueService.QueuePosition pos = id == null ? null : queue.positionOf(id);
            if (pos != null) {
                return AeroCommandService.ActionResult.ok(
                        "Queued for §f" + pos.group() + " §7(#" + pos.position() + "/" + pos.groupSize()
                                + ", " + pos.remainingSeconds() + "s left).");
            }
            return AeroCommandService.ActionResult.ok(
                    "Join queue " + (queue.isEnabled() ? "enabled" : "disabled")
                            + " — §f" + queue.totalQueued() + "§7 player(s) waiting across §f"
                            + queue.activeGroupCount() + "§7 group(s).");
        }
    }

    private static String formatSendSummary(
            int transferred,
            int skippedAlready,
            int skippedCapacity,
            int failed,
            String targetLabel
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("Sent §f").append(transferred).append("§a player(s) → §f").append(targetLabel).append("§a");
        List<String> notes = new ArrayList<>();
        if (skippedAlready > 0) {
            notes.add("skipped " + skippedAlready + " already on target");
        }
        if (skippedCapacity > 0) {
            notes.add("skipped " + skippedCapacity + " (target full)");
        }
        if (failed > 0) {
            notes.add("failed " + failed);
        }
        if (!notes.isEmpty()) {
            sb.append(" §7(").append(String.join(", ", notes)).append(")");
        }
        sb.append(".");
        return sb.toString();
    }
}
