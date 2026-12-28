package com.aelion.aero.bungee;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.common.AeroConstants;
import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.command.AeroCommandMessages;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.plugin.Command;
import net.md_5.bungee.api.plugin.TabExecutor;

final class AeroBungeeCommand extends Command implements TabExecutor {

    private final AeroBungeePlugin plugin;
    private final ConnectionTactics.RoundRobinState sendRoundRobin = new ConnectionTactics.RoundRobinState();

    AeroBungeeCommand(AeroBungeePlugin plugin) {
        // Null permission: outer gate is allowsAny in execute (admin/create imply info in code).
        super(AeroConstants.COMMAND_PROXY_PRIMARY, null, AeroConstants.COMMAND_PROXY_ALIAS);
        this.plugin = plugin;
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
        BungeePlatform platform = new BungeePlatform(sender);
        if (!Permissions.allowsAny(platform::hasPermission) && !platform.isSenderQueued()) {
            platform.send(AeroCommandMessages.noPermission());
            return;
        }
        AeroCommandService.execute(args, platform);
    }

    @Override
    public Iterable<String> onTabComplete(CommandSender sender, String[] args) {
        BungeePlatform platform = new BungeePlatform(sender);
        if (!Permissions.allowsAny(platform::hasPermission) && !platform.isSenderQueued()) {
            return Collections.emptyList();
        }
        List<String> names = plugin.getProxy().getPlayers().stream()
                .map(ProxiedPlayer::getName)
                .collect(Collectors.toList());
        return AeroCommandService.tabComplete(args, platform, names);
    }

    private final class BungeePlatform implements AeroCommandService.Platform {
        private final CommandSender sender;

        private BungeePlatform(CommandSender sender) {
            this.sender = sender;
        }

        @Override
        public void send(String legacyLine) {
            sender.sendMessage(BungeeBroadcastDispatcher.fromLegacyVisualOnly(legacyLine));
        }

        @Override
        public void sendAll(List<String> legacyLines) {
            for (String line : legacyLines) {
                send(line);
            }
        }

        @Override
        public boolean hasPermission(String permission) {
            return sender.hasPermission(permission);
        }

        @Override
        public void runAsync(Runnable task) {
            plugin.getProxy().getScheduler().runAsync(plugin, task);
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
            ProxiedPlayer player = plugin.getProxy().getPlayer(playerName.trim());
            if (player == null) {
                return false;
            }
            String sanitized = Strings.isBlank(message) ? "" : Strings.sanitizeMessage(message, 512, false);
            String reason = Strings.isBlank(sanitized) ? "Kicked by Aelion Aero." : sanitized;
            player.disconnect(BungeeBroadcastDispatcher.fromLegacyVisualOnly(reason));
            return true;
        }

        @Override
        public boolean transferPlayer(String playerName, String serverKey, String groupKey) {
            if (Strings.isBlank(playerName)) {
                return false;
            }
            ProxiedPlayer player = plugin.getProxy().getPlayer(playerName.trim());
            if (player == null) {
                return false;
            }
            BackendRegistryService registry = plugin.registryService();
            BungeeFleetService fleet = plugin.bungeeFleetService();
            List<FleetGroupSnapshot> fleetGroups = fleet == null
                    ? Collections.emptyList()
                    : fleet.cache().listGroups();
            // Fast path: resolve by cached registry group metadata without hitting Panel HTTP.
            if (Strings.isNotBlank(groupKey) && registry != null) {
                if (plugin.transfers().connectToGroup(player, groupKey, fleetGroups)) {
                    return true;
                }
            }
            ControlTransferRequest req = new ControlTransferRequest();
            req.setUuid(player.getUniqueId().toString());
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
                ServerInfo target = plugin.getProxy().getServerInfo(resolved.proxyServerName());
                if (target != null) {
                    plugin.transfers().connect(player, target);
                    return true;
                }
            }
            if (Strings.isNotBlank(groupKey) && Strings.isBlank(serverKey)) {
                JoinQueueService queue = plugin.joinQueueService();
                if (queue != null && queue.isEnabled()) {
                    return queue.enqueue(player.getUniqueId(), groupKey).isAccepted();
                }
            }
            return false;
        }

        @Override
        public List<String> onlinePlayerNames() {
            return plugin.getProxy().getPlayers().stream()
                    .map(ProxiedPlayer::getName)
                    .collect(Collectors.toList());
        }

        @Override
        public UUID senderId() {
            return sender instanceof ProxiedPlayer
                    ? ((ProxiedPlayer) sender).getUniqueId()
                    : null;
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

            BungeeFleetService fleet = plugin.bungeeFleetService();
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
            int backendCount = BackendRegistryService.copyServers(plugin.getProxy()).size();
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
                    .players(plugin.getProxy().getOnlineCount(), plugin.getProxy().getConfig().getPlayerLimit())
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
            for (ServerInfo info : BackendRegistryService.copyServers(plugin.getProxy()).values()) {
                if (info != null && Strings.isNotBlank(info.getName())) {
                    names.add(info.getName().trim());
                }
            }
            BungeeFleetService fleet = plugin.bungeeFleetService();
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
            BungeeFleetService fleet = plugin.bungeeFleetService();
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
            for (ProxiedPlayer p : plugin.getProxy().getPlayers()) {
                String current = p.getServer() != null && p.getServer().getInfo() != null
                        ? p.getServer().getInfo().getName()
                        : "";
                online.add(new MassTransferPlanner.PlayerLocation(p.getUniqueId(), p.getName(), current));
            }
            if (online.isEmpty()) {
                return AeroCommandService.ActionResult.ok("No online players to transfer.");
            }

            List<ConnectionTactics.Candidate> candidates = registry.registeredCandidates();
            BungeeFleetService fleet = plugin.bungeeFleetService();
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
                ProxiedPlayer player = plugin.getProxy().getPlayer(a.playerId());
                ServerInfo dest = plugin.getProxy().getServerInfo(a.targetServer());
                if (dest == null) {
                    dest = plugin.getProxy().getServerInfo(BackendRegistryService.sanitizeName(a.targetServer()));
                }
                if (player != null && dest != null) {
                    plugin.transfers().connect(player, dest);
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
                if (plugin.getProxy().getServerInfo(sanitized) != null) {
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

            BungeeFleetService fleet = plugin.bungeeFleetService();
            List<FleetGroupSnapshot> groups = fleet == null
                    ? Collections.emptyList()
                    : fleet.cache().listGroups();
            Set<String> members = MassTransferPlanner.serverNamesInGroup(
                    target, registry.registeredCandidates(), groups);
            List<String> registeredMembers = new ArrayList<>();
            for (String member : members) {
                if (plugin.getProxy().getServerInfo(member) != null) {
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
                BungeeFleetService fleet = plugin.bungeeFleetService();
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
            BungeeBroadcastDispatcher dispatcher = plugin.broadcastDispatcher();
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
