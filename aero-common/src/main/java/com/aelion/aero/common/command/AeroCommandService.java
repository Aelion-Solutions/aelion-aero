package com.aelion.aero.common.command;

import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.api.CreateServerRequest;
import com.aelion.aero.common.api.CreateServerResponse;
import com.aelion.aero.common.api.HttpPanelClient;
import com.aelion.aero.common.api.PanelApiException;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHealthResponse;
import com.aelion.aero.common.api.PanelNotConfiguredException;
import com.aelion.aero.common.api.ServerInfoResponse;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.BackendEntry;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.module.ModuleManager;
import com.aelion.aero.common.module.ModuleReport;
import com.aelion.aero.common.module.ModuleStatus;
import com.aelion.aero.common.util.Strings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Shared /ae (proxy) and /aes (backend) subcommand logic for Paper, Velocity, and Bungee.
 */
public final class AeroCommandService {

    public interface Platform {
        void send(String legacyLine);

        void sendAll(List<String> legacyLines);

        boolean hasPermission(String permission);

        void runAsync(Runnable task);

        void runSync(Runnable task);

        AeroConfig config();

        void reloadConfig() throws Exception;

        /** True for Velocity/Bungee; false for Paper/standalone. */
        default boolean isProxy() {
            return false;
        }

        /** Live proxy backends; empty on non-proxy platforms. */
        default List<BackendEntry> backendsSnapshot() {
            return Collections.emptyList();
        }

        /**
         * Kick an online player by exact name. Blank message → platform default reason.
         *
         * @return {@code true} if the player was online and kicked
         */
        default boolean kickPlayer(String playerName, String message) {
            return false;
        }

        /**
         * Transfer an online player. Exactly one of {@code serverKey}/{@code groupKey} is set.
         *
         * @return {@code true} if transfer was initiated
         */
        default boolean transferPlayer(String playerName, String serverKey, String groupKey) {
            return false;
        }

        /** Online player names for tab-complete (prefix-filtered by caller). */
        default List<String> onlinePlayerNames() {
            return Collections.emptyList();
        }

        /** Player UUID for the command sender, or {@code null} for console. */
        default UUID senderId() {
            return null;
        }

        /**
         * Enable or disable fleet notify for {@link #senderId()}.
         *
         * @return {@code true} if now enabled
         * @throws UnsupportedOperationException if notify is not wired on this platform
         */
        default boolean setNotifyEnabled(boolean enabled) {
            throw new UnsupportedOperationException("notify");
        }

        /** Whether fleet notify is enabled for {@link #senderId()}. */
        default boolean isNotifyEnabled() {
            return false;
        }

        /** {@code true} when this platform supports fleet notify. */
        default boolean supportsNotify() {
            return false;
        }

        /**
         * Panel HTTP client for this plugin. Default constructs a one-off client; production
         * platforms return a client that reuses the shared OkHttp instance.
         */
        default PanelClient panelClient() {
            return new HttpPanelClient(config());
        }

        /**
         * Live operator diagnostics snapshot for {@code /ae status} and {@code /aes status}.
         */
        default AeroStatusSnapshot statusSnapshot() {
            AeroConfig cfg = config();
            AeroConfig.ControlConfig ctrl = cfg == null ? AeroConfig.ControlConfig.disabled() : cfg.control();
            Runtime rt = Runtime.getRuntime();
            long usedMb = Math.max(0L, (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L));
            long maxMb = Math.max(0L, rt.maxMemory() / (1024L * 1024L));
            return AeroStatusSnapshot.builder()
                    .control(ctrl.enabled(), ctrl.enabled(), ctrl.bind() + ":" + ctrl.port())
                    .panel(cfg == null ? "" : cfg.panelHostForDisplay(),
                            cfg != null && cfg.isPanelConfigured(),
                            -1L)
                    .fleet(-1L, 0L, 0L, liveServerNames().size(), liveGroupNames().size())
                    .performance(null, null, Long.valueOf(usedMb), Long.valueOf(maxMb))
                    .build();
        }

        /**
         * Known live backend server names for tab-completion (never performs I/O).
         */
        default List<String> liveServerNames() {
            Set<String> names = new LinkedHashSet<>();
            for (BackendEntry entry : backendsSnapshot()) {
                if (entry != null && Strings.isNotBlank(entry.getName())) {
                    names.add(entry.getName().trim());
                }
            }
            return new ArrayList<>(names);
        }

        /**
         * Known live group names/ids for tab-completion (never performs I/O).
         */
        default List<String> liveGroupNames() {
            Set<String> groups = new LinkedHashSet<>();
            for (BackendEntry entry : backendsSnapshot()) {
                if (entry != null && Strings.isNotBlank(entry.getGroupId())) {
                    groups.add(entry.getGroupId().trim());
                }
            }
            return new ArrayList<>(groups);
        }

        /**
         * Execute a mass player transfer ({@code /ae send} / {@code /aes send}).
         * Invoked asynchronously via {@link #runAsync(Runnable)}.
         */
        default ActionResult sendPlayers(String sourceSelector, String targetSelector) {
            return ActionResult.error("Mass transfer is not supported on this server.");
        }

        /**
         * Execute a graceful drain command ({@code /ae drain} / {@code /aes drain}).
         * Invoked asynchronously via {@link #runAsync(Runnable)}.
         */
        default ActionResult drainTarget(DrainCommandArgs.DrainRequest request) {
            return ActionResult.error("Drain is not supported on this server.");
        }

        /**
         * Execute a maintenance toggle command ({@code /ae maintenance} / {@code /aes maintenance}).
         * Invoked asynchronously via {@link #runAsync(Runnable)}.
         */
        default ActionResult setMaintenance(DrainCommandArgs.MaintenanceRequest request) {
            return ActionResult.error("Maintenance toggle is not supported on this server.");
        }

        /**
         * Dispatch a broadcast message ({@code /ae broadcast} / {@code /aes broadcast}).
         */
        default ActionResult broadcast(ControlBroadcastRequest request) {
            return ActionResult.error("Broadcast is not supported on this server.");
        }

        /** Modules of this server, for {@code /ae modules} and {@code /aes modules}. */
        default ModuleReport modules() {
            return ModuleReport.off();
        }

        /**
         * Read a module's settings again. Runs through {@link #runSync(Runnable)}.
         */
        default ActionResult reloadModule(String id) {
            return ActionResult.error("Modules are not supported on this server.");
        }

        /** Whether the command sender is currently waiting in the proxy auto-scale join queue. */
        default boolean isSenderQueued() {
            return false;
        }

        /** Leave the proxy auto-scale join queue for {@link #senderId()}. */
        default ActionResult leaveQueue() {
            return ActionResult.error("Join queue is only available on proxy servers.");
        }

        /** Inspect join queue status (sender position and/or total queued). */
        default ActionResult queueStatus() {
            return ActionResult.error("Join queue is only available on proxy servers.");
        }
    }

    public static final class ActionResult {
        private final boolean ok;
        private final String message;

        private ActionResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message == null ? "" : message;
        }

        public static ActionResult ok(String message) {
            return new ActionResult(true, message);
        }

        public static ActionResult error(String message) {
            return new ActionResult(false, message);
        }

        public boolean isOk() {
            return ok;
        }

        public String message() {
            return message;
        }
    }

    private AeroCommandService() {
    }

    public static void execute(String[] args, Platform platform) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        boolean canInfo = Permissions.allowsInfo(platform::hasPermission);
        boolean canAdmin = Permissions.allowsAdmin(platform::hasPermission);
        boolean canCreate = Permissions.allowsCreate(platform::hasPermission);
        boolean canSend = Permissions.allowsSend(platform::hasPermission);
        boolean canDrain = Permissions.allowsDrain(platform::hasPermission);
        boolean canBroadcast = Permissions.allowsBroadcast(platform::hasPermission);
        switch (sub) {
            case "help":
                if (!requirePerm(platform, canInfo)) {
                    return;
                }
                platform.sendAll(AeroCommandMessages.help(
                        platform.isProxy(), canInfo, canAdmin, canCreate, canSend, canDrain, canBroadcast));
                break;
            case "info":
                if (!requirePerm(platform, canInfo)) {
                    return;
                }
                platform.sendAll(AeroCommandMessages.info(platform.config()));
                break;
            case "status":
                if (!requirePerm(platform, canInfo)) {
                    return;
                }
                platform.sendAll(AeroCommandMessages.formatStatus(
                        platform.statusSnapshot(), platform.isProxy()));
                break;
            case "reload":
                if (!requirePerm(platform, canAdmin)) {
                    return;
                }
                try {
                    platform.reloadConfig();
                    platform.send(AeroCommandMessages.reloaded());
                } catch (Exception e) {
                    platform.send(AeroCommandMessages.reloadFailed(e.getMessage()));
                }
                break;
            case "ping":
                if (!requirePerm(platform, canInfo)) {
                    return;
                }
                ping(platform);
                break;
            case "servers":
                if (!requirePerm(platform, canInfo)) {
                    return;
                }
                servers(platform, args);
                break;
            case "backends":
                if (!requirePerm(platform, canInfo)) {
                    return;
                }
                backends(platform, args);
                break;
            case "create-server":
                if (!requirePerm(platform, canCreate)) {
                    return;
                }
                createServer(platform, args);
                break;
            case "kick":
                if (!requirePerm(platform, canAdmin)) {
                    return;
                }
                kick(platform, args);
                break;
            case "transfer":
                if (!requirePerm(platform, canAdmin)) {
                    return;
                }
                transfer(platform, args);
                break;
            case "send":
                if (!requirePerm(platform, canSend)) {
                    return;
                }
                send(platform, args);
                break;
            case "drain":
                if (!requirePerm(platform, canDrain)) {
                    return;
                }
                drain(platform, args);
                break;
            case "maintenance":
                if (!requirePerm(platform, canDrain)) {
                    return;
                }
                maintenance(platform, args);
                break;
            case "broadcast":
                if (!requirePerm(platform, canBroadcast)) {
                    return;
                }
                broadcast(platform, args);
                break;
            case "modules":
                if (!requirePerm(platform, args.length > 1 ? canAdmin : canInfo)) {
                    return;
                }
                modules(platform, args);
                break;
            case "queue":
                queue(platform, args, canInfo);
                break;
            case "notify":
                if (!requirePerm(platform, canInfo)) {
                    return;
                }
                fleetNotify(platform, args);
                break;
            default:
                platform.send(AeroCommandMessages.unknownSubcommand(sub, platform.isProxy()));
                break;
        }
    }

    /**
     * Read a module's settings again.
     *
     * @param modules modules of this server, or {@code null} while Aero is not running
     */
    public static ActionResult reloadModule(ModuleManager modules, String id) {
        String problem = modules == null ? "Modules are not running." : modules.reload(id);
        return problem == null
                ? ActionResult.ok("Module " + id + " reloaded.")
                : ActionResult.error(problem);
    }

    private static void modules(final Platform platform, String[] args) {
        if (args.length == 1) {
            platform.sendAll(AeroCommandMessages.formatModules(platform.modules()));
            return;
        }
        if (args.length != 3 || !"reload".equalsIgnoreCase(args[1])) {
            platform.send(AeroCommandMessages.modulesUsage(platform.isProxy()));
            return;
        }
        final String id = args[2].toLowerCase(Locale.ROOT);
        platform.runSync(() -> {
            ActionResult result = platform.reloadModule(id);
            platform.send(result.isOk()
                    ? AeroCommandStyle.success(result.message())
                    : AeroCommandStyle.error(result.message()));
        });
    }

    private static boolean requirePerm(Platform platform, boolean allowed) {
        if (allowed) {
            return true;
        }
        platform.send(AeroCommandMessages.noPermission());
        return false;
    }

    public static List<String> tabComplete(String[] args) {
        return tabComplete(args, false);
    }

    public static List<String> tabComplete(String[] args, boolean proxy) {
        return tabComplete(args, proxy, Collections.emptyList());
    }

    public static List<String> tabComplete(String[] args, boolean proxy, List<String> onlinePlayers) {
        return tabComplete(args, proxy, onlinePlayers, true, true, true);
    }

    public static List<String> tabComplete(
            String[] args,
            boolean proxy,
            List<String> onlinePlayers,
            boolean canInfo,
            boolean canAdmin,
            boolean canCreate
    ) {
        return tabComplete(
                args,
                proxy,
                onlinePlayers,
                Collections.emptyList(),
                Collections.emptyList(),
                canInfo,
                canAdmin,
                canCreate,
                canAdmin,
                canAdmin,
                canAdmin,
                false);
    }

    public static List<String> tabComplete(
            String[] args,
            boolean proxy,
            List<String> onlinePlayers,
            List<String> liveServers,
            List<String> liveGroups,
            boolean canInfo,
            boolean canAdmin,
            boolean canCreate,
            boolean canSend,
            boolean canDrain
    ) {
        return tabComplete(
                args,
                proxy,
                onlinePlayers,
                liveServers,
                liveGroups,
                canInfo,
                canAdmin,
                canCreate,
                canSend,
                canDrain,
                canAdmin,
                false);
    }

    public static List<String> tabComplete(
            String[] args,
            boolean proxy,
            List<String> onlinePlayers,
            List<String> liveServers,
            List<String> liveGroups,
            boolean canInfo,
            boolean canAdmin,
            boolean canCreate,
            boolean canSend,
            boolean canDrain,
            boolean canBroadcast,
            boolean senderQueued
    ) {
        List<String> servers = liveServers == null ? Collections.emptyList() : liveServers;
        List<String> groups = liveGroups == null ? Collections.emptyList() : liveGroups;
        List<String> players = onlinePlayers == null ? Collections.emptyList() : onlinePlayers;

        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            Stream<String> roots = Stream.empty();
            if (canInfo) {
                roots = Stream.of("help", "info", "status", "ping", "servers", "modules");
            }
            if (canAdmin) {
                roots = Stream.concat(roots, Stream.of("reload", "kick", "transfer"));
            }
            if (canSend) {
                roots = Stream.concat(roots, Stream.of("send"));
            }
            if (canDrain) {
                roots = Stream.concat(roots, Stream.of("drain", "maintenance"));
            }
            if (canBroadcast) {
                roots = Stream.concat(roots, Stream.of("broadcast"));
            }
            if (proxy && canInfo) {
                roots = Stream.concat(roots, Stream.of("notify", "backends", "queue"));
            } else if (proxy && senderQueued) {
                roots = Stream.concat(roots, Stream.of("queue"));
            }
            if (proxy && canCreate) {
                roots = Stream.concat(roots, Stream.of("create-server"));
            }
            return roots.distinct().filter(s -> s.startsWith(prefix)).collect(Collectors.toList());
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            if (canAdmin && "modules".equals(sub)) {
                return filterByPrefix(Collections.singletonList("reload"), prefix);
            }
            if (canBroadcast && "broadcast".equals(sub)) {
                return Stream.of("chat", "title", "actionbar")
                        .filter(s -> s.startsWith(prefix))
                        .collect(Collectors.toList());
            }
            if (proxy && (canInfo || senderQueued) && "queue".equals(sub)) {
                return Stream.of("leave", "status")
                        .filter(s -> s.startsWith(prefix))
                        .collect(Collectors.toList());
            }
            if (canInfo && "servers".equals(sub)) {
                return Stream.of("list").filter(s -> s.startsWith(prefix)).collect(Collectors.toList());
            }
            if (proxy && canInfo && "notify".equals(sub)) {
                return Stream.of("on", "off").filter(s -> s.startsWith(prefix)).collect(Collectors.toList());
            }
            if (proxy && canInfo && "backends".equals(sub)) {
                return Stream.of("list").filter(s -> s.startsWith(prefix)).collect(Collectors.toList());
            }
            if (canAdmin && ("kick".equals(sub) || "transfer".equals(sub))) {
                return filterByPrefix(players, prefix);
            }
            if (canSend && "send".equals(sub)) {
                List<String> options = new ArrayList<>();
                options.add("all");
                if (proxy) {
                    for (String s : servers) {
                        if (Strings.isNotBlank(s)) {
                            options.add("server:" + s);
                        }
                    }
                    for (String g : groups) {
                        if (Strings.isNotBlank(g)) {
                            options.add("group:" + g);
                        }
                    }
                }
                return filterByPrefix(options, prefix);
            }
            if (canDrain && "drain".equals(sub)) {
                List<String> options = new ArrayList<>();
                options.add("cancel");
                if (proxy) {
                    options.add("self");
                    for (String s : servers) {
                        if (Strings.isNotBlank(s)) {
                            options.add(s);
                        }
                    }
                    for (String g : groups) {
                        if (Strings.isNotBlank(g)) {
                            options.add("group:" + g);
                        }
                    }
                } else {
                    for (String g : groups) {
                        if (Strings.isNotBlank(g)) {
                            options.add(g);
                        }
                    }
                    options.add("0");
                    options.add("5");
                    options.add("10");
                    options.add("30");
                }
                return filterByPrefix(options, prefix);
            }
            if (canDrain && "maintenance".equals(sub)) {
                return Stream.of("on", "off").filter(s -> s.startsWith(prefix)).collect(Collectors.toList());
            }
        }
        if (canInfo && args.length == 3 && "servers".equals(sub) && "list".equalsIgnoreCase(args[1])) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            return Stream.of("--names").filter(s -> s.startsWith(prefix)).collect(Collectors.toList());
        }
        if (canAdmin && args.length >= 3 && "transfer".equals(sub)) {
            String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
            List<String> options = new ArrayList<>();
            if (prefix.startsWith("server:")) {
                for (String s : servers) {
                    if (Strings.isNotBlank(s)) {
                        options.add("server:" + s);
                    }
                }
            } else if (prefix.startsWith("group:")) {
                for (String g : groups) {
                    if (Strings.isNotBlank(g)) {
                        options.add("group:" + g);
                    }
                }
            } else {
                if (servers.isEmpty()) {
                    options.add("server=");
                } else {
                    for (String s : servers) {
                        if (Strings.isNotBlank(s)) {
                            options.add("server=" + s);
                        }
                    }
                }
                if (groups.isEmpty()) {
                    options.add("group=");
                } else {
                    for (String g : groups) {
                        if (Strings.isNotBlank(g)) {
                            options.add("group=" + g);
                        }
                    }
                }
            }
            return filterByPrefix(options, prefix);
        }
        if (canSend && args.length == 3 && "send".equals(sub)) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            List<String> options = new ArrayList<>();
            if (prefix.startsWith("server:")) {
                for (String s : servers) {
                    if (Strings.isNotBlank(s)) {
                        options.add("server:" + s);
                    }
                }
            } else if (prefix.startsWith("group:")) {
                for (String g : groups) {
                    if (Strings.isNotBlank(g)) {
                        options.add("group:" + g);
                    }
                }
            } else {
                for (String s : servers) {
                    if (Strings.isNotBlank(s)) {
                        options.add(s);
                    }
                }
                for (String g : groups) {
                    if (Strings.isNotBlank(g)) {
                        options.add("group:" + g);
                        options.add(g);
                    }
                }
            }
            return filterByPrefix(options, prefix);
        }
        if (canDrain && "drain".equals(sub)) {
            String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
            if (proxy && args.length == 3) {
                List<String> options = new ArrayList<>();
                if ("cancel".equalsIgnoreCase(args[1])) {
                    options.add("self");
                    for (String s : servers) {
                        if (Strings.isNotBlank(s)) {
                            options.add(s);
                        }
                    }
                    for (String g : groups) {
                        if (Strings.isNotBlank(g)) {
                            options.add("group:" + g);
                        }
                    }
                } else {
                    options.add("cancel");
                    for (String g : groups) {
                        if (Strings.isNotBlank(g)) {
                            options.add(g);
                            options.add("group:" + g);
                        }
                    }
                    options.add("0");
                    options.add("5");
                    options.add("10");
                    options.add("30");
                }
                return filterByPrefix(options, prefix);
            }
            if ((proxy && args.length == 4 && !"cancel".equalsIgnoreCase(args[1]) && !"cancel".equalsIgnoreCase(args[2]))
                    || (!proxy && args.length == 3 && !"cancel".equalsIgnoreCase(args[1]))) {
                return Stream.of("0", "5", "10", "15", "30", "60")
                        .filter(s -> s.startsWith(prefix))
                        .collect(Collectors.toList());
            }
        }
        if (canDrain && proxy && args.length == 3 && "maintenance".equals(sub)) {
            String prefix = args[2].toLowerCase(Locale.ROOT);
            List<String> options = new ArrayList<>();
            for (String g : groups) {
                if (Strings.isNotBlank(g)) {
                    if (prefix.startsWith("group:")) {
                        options.add("group:" + g);
                    } else {
                        options.add(g);
                        options.add("group:" + g);
                    }
                }
            }
            return filterByPrefix(options, prefix);
        }
        return Collections.emptyList();
    }

    /** Tab-complete using the caller's live permission set and live servers/groups. */
    public static List<String> tabComplete(String[] args, Platform platform, List<String> onlinePlayers) {
        if (args.length == 3 && "modules".equalsIgnoreCase(args[0]) && "reload".equalsIgnoreCase(args[1])) {
            if (!Permissions.allowsAdmin(platform::hasPermission)) {
                return Collections.emptyList();
            }
            List<String> ids = platform.modules().modules().stream()
                    .map(ModuleStatus::getId)
                    .collect(Collectors.toList());
            return filterByPrefix(ids, args[2].toLowerCase(Locale.ROOT));
        }
        return tabComplete(
                args,
                platform.isProxy(),
                onlinePlayers,
                platform.liveServerNames(),
                platform.liveGroupNames(),
                Permissions.allowsInfo(platform::hasPermission),
                Permissions.allowsAdmin(platform::hasPermission),
                Permissions.allowsCreate(platform::hasPermission),
                Permissions.allowsSend(platform::hasPermission),
                Permissions.allowsDrain(platform::hasPermission),
                Permissions.allowsBroadcast(platform::hasPermission),
                platform.isSenderQueued());
    }

    private static List<String> filterByPrefix(List<String> candidates, String lowerPrefix) {
        Set<String> seen = new LinkedHashSet<>();
        for (String item : candidates) {
            if (item != null && item.toLowerCase(Locale.ROOT).startsWith(lowerPrefix)) {
                seen.add(item);
            }
        }
        return new ArrayList<>(seen);
    }

    private static void fleetNotify(Platform platform, String[] args) {
        if (!platform.isProxy()) {
            platform.send(AeroCommandMessages.proxyOnly("notify"));
            return;
        }
        if (!platform.supportsNotify()) {
            platform.send(AeroCommandMessages.notifyUnavailable());
            return;
        }
        if (platform.senderId() == null) {
            platform.send(AeroCommandMessages.notifyPlayerOnly());
            return;
        }
        Boolean force = null;
        if (args.length >= 2 && Strings.isNotBlank(args[1])) {
            String mode = args[1].trim().toLowerCase(Locale.ROOT);
            if ("on".equals(mode) || "enable".equals(mode) || "true".equals(mode) || "1".equals(mode)) {
                force = true;
            } else if ("off".equals(mode)
                    || "disable".equals(mode)
                    || "false".equals(mode)
                    || "0".equals(mode)) {
                force = false;
            } else {
                platform.send(AeroCommandMessages.notifyUsage(true));
                return;
            }
        }
        boolean enabled;
        try {
            if (force == null) {
                enabled = !platform.isNotifyEnabled();
                platform.setNotifyEnabled(enabled);
            } else {
                enabled = platform.setNotifyEnabled(force);
            }
        } catch (UnsupportedOperationException e) {
            platform.send(AeroCommandMessages.notifyUnavailable());
            return;
        }
        platform.send(AeroCommandMessages.notifyEnabled(enabled));
    }

    private static void kick(Platform platform, String[] args) {
        if (args.length < 2 || Strings.isBlank(args[1])) {
            platform.send(AeroCommandMessages.kickUsage(platform.isProxy()));
            return;
        }
        String playerName = args[1].trim();
        String message = args.length > 2
                ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length))
                : "";
        boolean ok = platform.kickPlayer(playerName, message);
        if (ok) {
            platform.send(AeroCommandMessages.kickOk(playerName));
        } else {
            platform.send(AeroCommandMessages.playerOffline(playerName));
        }
    }

    private static void transfer(Platform platform, String[] args) {
        if (args.length < 3) {
            platform.send(AeroCommandMessages.transferUsage(platform.isProxy()));
            return;
        }
        final String playerName = args[1].trim();
        Map<String, String> kv = parseKeyValues(args, 2);
        String serverKey = firstNonBlank(kv.get("server"), kv.get("serverid"), kv.get("servername"));
        String groupKey = firstNonBlank(kv.get("group"), kv.get("groupid"), kv.get("groupname"));
        for (int i = 2; i < args.length; i++) {
            String sVal = MassTransferPlanner.extractPrefixedValue(args[i], "server");
            if (Strings.isNotBlank(sVal) && Strings.isBlank(serverKey)) {
                serverKey = sVal;
            }
            String gVal = MassTransferPlanner.extractPrefixedValue(args[i], "group");
            if (Strings.isNotBlank(gVal) && Strings.isBlank(groupKey)) {
                groupKey = gVal;
            }
        }
        final String resolvedServerKey = serverKey;
        final String resolvedGroupKey = groupKey;
        final boolean hasServer = Strings.isNotBlank(resolvedServerKey);
        final boolean hasGroup = Strings.isNotBlank(resolvedGroupKey);
        if (hasServer == hasGroup) {
            platform.send(AeroCommandMessages.transferUsage(platform.isProxy()));
            return;
        }
        final String targetLabel = hasServer ? resolvedServerKey : resolvedGroupKey;
        platform.runAsync(() -> {
            boolean ok;
            try {
                ok = platform.transferPlayer(
                        playerName,
                        hasServer ? resolvedServerKey : null,
                        hasGroup ? resolvedGroupKey : null);
            } catch (RuntimeException e) {
                ok = false;
            }
            final boolean result = ok;
            platform.runSync(() -> {
                if (result) {
                    platform.send(AeroCommandMessages.transferOk(playerName, targetLabel));
                } else {
                    platform.send(AeroCommandMessages.transferFailed(playerName));
                }
            });
        });
    }

    private static void send(Platform platform, String[] args) {
        if (args.length < 3 || Strings.isBlank(args[1]) || Strings.isBlank(args[2])) {
            platform.send(AeroCommandMessages.sendUsage(platform.isProxy()));
            return;
        }
        final String source = args[1].trim();
        final String target = args[2].trim();
        String lowerSource = source.toLowerCase(Locale.ROOT);
        if (!"all".equals(lowerSource)
                && MassTransferPlanner.extractPrefixedValue(source, "server") == null
                && MassTransferPlanner.extractPrefixedValue(source, "group") == null) {
            platform.send(AeroCommandMessages.sendUsage(platform.isProxy()));
            return;
        }
        platform.runAsync(() -> {
            ActionResult result;
            try {
                result = platform.sendPlayers(source, target);
            } catch (RuntimeException e) {
                result = ActionResult.error("Send failed: " + e.getMessage());
            }
            final ActionResult finalResult = result == null
                    ? ActionResult.error("Send failed.")
                    : result;
            platform.runSync(() -> platform.send(
                    finalResult.isOk()
                            ? AeroCommandStyle.success(finalResult.message())
                            : AeroCommandStyle.error(finalResult.message())));
        });
    }

    private static void drain(Platform platform, String[] args) {
        final DrainCommandArgs.DrainRequest request = DrainCommandArgs.parseDrain(args, platform.isProxy());
        if (!request.isValid()) {
            if (Strings.isNotBlank(request.error())) {
                platform.send(AeroCommandStyle.error(request.error()));
            } else {
                platform.send(AeroCommandMessages.drainUsage(platform.isProxy()));
            }
            return;
        }
        platform.runAsync(() -> {
            ActionResult result;
            try {
                result = platform.drainTarget(request);
            } catch (RuntimeException e) {
                result = ActionResult.error("Drain failed: " + e.getMessage());
            }
            final ActionResult finalResult = result == null
                    ? ActionResult.error("Drain failed.")
                    : result;
            platform.runSync(() -> platform.send(
                    finalResult.isOk()
                            ? AeroCommandStyle.success(finalResult.message())
                            : AeroCommandStyle.error(finalResult.message())));
        });
    }

    private static void maintenance(Platform platform, String[] args) {
        final DrainCommandArgs.MaintenanceRequest request =
                DrainCommandArgs.parseMaintenance(args, platform.isProxy());
        if (!request.isValid()) {
            if (Strings.isNotBlank(request.error())) {
                platform.send(AeroCommandStyle.error(request.error()));
            } else {
                platform.send(AeroCommandMessages.maintenanceUsage(platform.isProxy()));
            }
            return;
        }
        platform.runAsync(() -> {
            ActionResult result;
            try {
                result = platform.setMaintenance(request);
            } catch (RuntimeException e) {
                result = ActionResult.error("Maintenance failed: " + e.getMessage());
            }
            final ActionResult finalResult = result == null
                    ? ActionResult.error("Maintenance failed.")
                    : result;
            platform.runSync(() -> platform.send(
                    finalResult.isOk()
                            ? AeroCommandStyle.success(finalResult.message())
                            : AeroCommandStyle.error(finalResult.message())));
        });
    }

    private static void broadcast(Platform platform, String[] args) {
        if (args.length < 3 || Strings.isBlank(args[1])) {
            platform.send(AeroCommandMessages.broadcastUsage(platform.isProxy()));
            return;
        }
        ControlBroadcastRequest.Type type = ControlBroadcastRequest.Type.parse(args[1]);
        if (type == null) {
            platform.send(AeroCommandMessages.broadcastUsage(platform.isProxy()));
            return;
        }
        String rawMessage = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim();
        if (rawMessage.isEmpty()) {
            platform.send(AeroCommandMessages.broadcastUsage(platform.isProxy()));
            return;
        }
        ControlBroadcastRequest request = new ControlBroadcastRequest();
        request.setType(type.wire());
        if (type == ControlBroadcastRequest.Type.TITLE) {
            int sep = rawMessage.indexOf('|');
            if (sep >= 0) {
                request.setMessage(rawMessage.substring(0, sep).trim());
                request.setSubtitle(rawMessage.substring(sep + 1).trim());
            } else {
                request.setMessage(rawMessage);
            }
        } else {
            request.setMessage(rawMessage);
        }
        String validationError = request.validate();
        if (validationError != null) {
            platform.send(AeroCommandStyle.error(validationError));
            return;
        }
        ActionResult result;
        try {
            result = platform.broadcast(request);
        } catch (RuntimeException e) {
            result = ActionResult.error("Broadcast failed: " + e.getMessage());
        }
        if (result == null) {
            result = ActionResult.error("Broadcast failed.");
        }
        platform.send(result.isOk()
                ? AeroCommandStyle.success(result.message())
                : AeroCommandStyle.error(result.message()));
    }

    private static void queue(Platform platform, String[] args, boolean canInfo) {
        if (!platform.isProxy()) {
            platform.send(AeroCommandMessages.proxyOnly("queue"));
            return;
        }
        if (!canInfo && !platform.isSenderQueued()) {
            platform.send(AeroCommandMessages.noPermission());
            return;
        }
        String action = args.length < 2 || Strings.isBlank(args[1])
                ? "status"
                : args[1].trim().toLowerCase(Locale.ROOT);
        if ("leave".equals(action)) {
            if (platform.senderId() == null) {
                platform.send(AeroCommandStyle.warn("Queue leave is only available to players (not console)."));
                return;
            }
            ActionResult result = platform.leaveQueue();
            platform.send(result.isOk()
                    ? AeroCommandStyle.success(result.message())
                    : AeroCommandStyle.warn(result.message()));
            return;
        }
        if ("status".equals(action)) {
            ActionResult result = platform.queueStatus();
            platform.send(result.isOk()
                    ? AeroCommandStyle.info(result.message())
                    : AeroCommandStyle.warn(result.message()));
            return;
        }
        platform.send(AeroCommandMessages.queueUsage());
    }

    private static String firstNonBlank(String a, String b, String c) {
        if (Strings.isNotBlank(a)) {
            return a;
        }
        if (Strings.isNotBlank(b)) {
            return b;
        }
        if (Strings.isNotBlank(c)) {
            return c;
        }
        return null;
    }

    private static void ping(Platform platform) {
        AeroConfig config = platform.config();
        if (!config.isPanelConfigured()) {
            platform.send(AeroCommandMessages.panelNotConfigured());
            return;
        }

        platform.send(AeroCommandStyle.info("Pinging panel…"));
        platform.runAsync(() -> {
            String result = pingPanel(platform);
            platform.runSync(() -> platform.send(result));
        });
    }

    private static String pingPanel(Platform platform) {
        PanelClient client = platform.panelClient();
        try {
            PanelHealthResponse health = client.ping();
            return AeroCommandMessages.pingOk(health.isOk(), health.getVersion());
        } catch (PanelNotConfiguredException e) {
            return AeroCommandMessages.panelNotConfigured();
        } catch (PanelApiException e) {
            try {
                ServerInfoResponse info = client.getServerInfo();
                return AeroCommandMessages.pingReachable(info.getName(), info.getStatus());
            } catch (PanelApiException nested) {
                if (nested.statusCode() <= 0) {
                    return AeroCommandMessages.pingFailed(nested.getMessage());
                }
                return AeroCommandMessages.pingHttpError(nested.statusCode(), nested.responseBody());
            }
        } catch (RuntimeException e) {
            return AeroCommandMessages.pingFailed(e.getMessage());
        }
    }

    private static void servers(Platform platform, String[] args) {
        if (args.length < 2 || !"list".equalsIgnoreCase(args[1])) {
            platform.send(AeroCommandMessages.serversUsage(platform.isProxy()));
            return;
        }
        boolean namesOnly = false;
        for (int i = 2; i < args.length; i++) {
            if ("--names".equalsIgnoreCase(args[i]) || "names".equalsIgnoreCase(args[i])) {
                namesOnly = true;
            }
        }
        if (!platform.config().isPanelConfigured()) {
            platform.send(AeroCommandMessages.panelNotConfigured());
            return;
        }

        platform.send(AeroCommandStyle.info("Loading servers…"));
        final boolean names = namesOnly;
        platform.runAsync(() -> {
            List<String> lines;
            try {
                List<ServerInfoResponse> servers = platform.panelClient().listServers();
                lines = AeroCommandMessages.formatServerList(servers, names);
            } catch (PanelNotConfiguredException e) {
                lines = Collections.singletonList(AeroCommandMessages.panelNotConfigured());
            } catch (PanelApiException e) {
                lines = Collections.singletonList(
                        AeroCommandMessages.pingHttpError(e.statusCode(), e.responseBody()));
            } catch (RuntimeException e) {
                lines = Collections.singletonList(
                        AeroCommandStyle.error("List failed: " + e.getMessage()));
            }
            final List<String> out = lines;
            platform.runSync(() -> platform.sendAll(out));
        });
    }

    private static void backends(Platform platform, String[] args) {
        if (!platform.isProxy()) {
            platform.send(AeroCommandMessages.proxyOnly("backends"));
            return;
        }
        if (args.length >= 2
                && !"list".equalsIgnoreCase(args[1])
                && !Strings.isBlank(args[1])) {
            platform.send(AeroCommandMessages.backendsUsage());
            return;
        }
        platform.sendAll(AeroCommandMessages.formatBackendList(platform.backendsSnapshot()));
    }

    private static void createServer(Platform platform, String[] args) {
        if (!platform.isProxy()) {
            platform.send(AeroCommandMessages.proxyOnly("create-server"));
            return;
        }

        Map<String, String> kv = parseKeyValues(args, 1);
        String name = kv.get("name");
        String template = firstNonBlank(kv.get("template"), kv.get("templatename"));
        String software = kv.get("software");
        String version = kv.get("version");

        if (Strings.isBlank(name)) {
            platform.send(AeroCommandMessages.createUsageServer());
            return;
        }

        boolean hasTemplate = Strings.isNotBlank(template);
        boolean hasSoftware = Strings.isNotBlank(software);
        boolean hasVersion = Strings.isNotBlank(version);

        if (hasTemplate && (hasSoftware || hasVersion)) {
            platform.send(AeroCommandStyle.error("Use either template= OR software=+version=, not both."));
            return;
        }
        if (!hasTemplate && !(hasSoftware && hasVersion)) {
            platform.send(AeroCommandMessages.createUsageServer());
            return;
        }

        if (!platform.config().isPanelConfigured()) {
            platform.send(AeroCommandMessages.panelNotConfigured());
            return;
        }

        CreateServerRequest req = new CreateServerRequest();
        req.setName(name);
        if (hasTemplate) {
            req.setTemplate(template);
        } else {
            req.setSoftware(software);
            req.setVersion(version);
        }
        if (kv.containsKey("memory")) {
            try {
                req.setMemory(Integer.parseInt(kv.get("memory")));
            } catch (NumberFormatException e) {
                platform.send(AeroCommandStyle.error("Invalid memory value."));
                return;
            }
        }
        if (kv.containsKey("nodeid")) {
            req.setNodeId(kv.get("nodeid"));
        } else if (kv.containsKey("nodeId")) {
            req.setNodeId(kv.get("nodeId"));
        }
        if (kv.containsKey("role")) {
            req.setRole(kv.get("role"));
        }
        if (kv.containsKey("autostart")) {
            req.setAutoStart(parseBoolean(kv.get("autostart")));
        } else if (kv.containsKey("autoStart")) {
            req.setAutoStart(parseBoolean(kv.get("autoStart")));
        } else {
            req.setAutoStart(true);
        }

        platform.send(AeroCommandStyle.info("Creating server…"));
        platform.runAsync(() -> {
            String result;
            try {
                CreateServerResponse created = platform.panelClient().createServer(req);
                result = AeroCommandMessages.createServerOk(
                        nullToDash(created.getId()),
                        nullToDash(created.getName()),
                        nullToDash(created.getStatus()));
            } catch (PanelNotConfiguredException e) {
                result = AeroCommandMessages.panelNotConfigured();
            } catch (PanelApiException e) {
                result = AeroCommandMessages.pingHttpError(e.statusCode(), e.responseBody());
            } catch (RuntimeException e) {
                result = AeroCommandStyle.error("Create failed: " + e.getMessage());
            }
            final String message = result;
            platform.runSync(() -> platform.send(message));
        });
    }

    private static Boolean parseBoolean(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(v) || "yes".equals(v) || "1".equals(v)) {
            return true;
        }
        if ("false".equals(v) || "no".equals(v) || "0".equals(v)) {
            return false;
        }
        return null;
    }

    private static String firstNonBlank(String a, String b) {
        if (Strings.isNotBlank(a)) {
            return a;
        }
        if (Strings.isNotBlank(b)) {
            return b;
        }
        return null;
    }

    private static Map<String, String> parseKeyValues(String[] args, int startIndex) {
        Map<String, String> map = new HashMap<>();
        for (int i = startIndex; i < args.length; i++) {
            String part = args[i];
            int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = part.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String value = part.substring(eq + 1).trim();
            map.put(key, value);
            map.put(part.substring(0, eq).trim(), value);
        }
        return map;
    }

    private static String nullToDash(String value) {
        return Strings.isBlank(value) ? "-" : value;
    }
}
