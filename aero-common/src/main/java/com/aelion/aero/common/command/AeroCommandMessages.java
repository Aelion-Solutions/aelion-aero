package com.aelion.aero.common.command;

import com.aelion.aero.common.AeroConstants;
import com.aelion.aero.common.AeroVersion;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.BackendEntry;
import com.aelion.aero.common.module.ModuleReport;
import com.aelion.aero.common.module.ModuleStatus;
import com.aelion.aero.common.util.Strings;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Shared operator-facing strings for /ae (proxy) and /aes (backend) commands (legacy § colors + prefix).
 */
public final class AeroCommandMessages {

    private AeroCommandMessages() {
    }

    public static List<String> help(boolean proxy) {
        return help(proxy, true, true, true, true, true, true);
    }

    /**
     * @param canInfo  show read-level verbs (help/info/status/ping/servers/notify/backends)
     * @param canAdmin show reload/kick/transfer
     * @param canCreate show create-server (proxy only)
     */
    public static List<String> help(boolean proxy, boolean canInfo, boolean canAdmin, boolean canCreate) {
        return help(proxy, canInfo, canAdmin, canCreate, canAdmin, canAdmin, canAdmin);
    }

    /**
     * @param canInfo   show read-level verbs (help/info/status/ping/servers/notify/backends)
     * @param canAdmin  show reload/kick/transfer
     * @param canCreate show create-server (proxy only)
     * @param canSend   show mass transfer (`send`)
     * @param canDrain  show drain &amp; maintenance verbs
     */
    public static List<String> help(
            boolean proxy,
            boolean canInfo,
            boolean canAdmin,
            boolean canCreate,
            boolean canSend,
            boolean canDrain
    ) {
        return help(proxy, canInfo, canAdmin, canCreate, canSend, canDrain, canAdmin);
    }

    /**
     * @param canInfo      show read-level verbs (help/info/status/ping/servers/notify/backends)
     * @param canAdmin     show reload/kick/transfer
     * @param canCreate    show create-server (proxy only)
     * @param canSend      show mass transfer (`send`)
     * @param canDrain     show drain &amp; maintenance verbs
     * @param canBroadcast show broadcast verb
     */
    public static List<String> help(
            boolean proxy,
            boolean canInfo,
            boolean canAdmin,
            boolean canCreate,
            boolean canSend,
            boolean canDrain,
            boolean canBroadcast
    ) {
        String cmd = AeroConstants.commandRoot(proxy);
        List<String> lines = new ArrayList<>();
        lines.add(AeroCommandStyle.success(AeroConstants.NAME + " §fv" + AeroVersion.VERSION));
        if (canInfo) {
            lines.add(AeroCommandStyle.info("/" + cmd + " help §8— §7show this help"));
            lines.add(AeroCommandStyle.info("/" + cmd + " info §8— §7plugin and panel config"));
            lines.add(AeroCommandStyle.info("/" + cmd + " status §8— §7live operator diagnostics"));
        }
        if (canAdmin) {
            lines.add(AeroCommandStyle.info("/" + cmd + " reload §8— §7reload config"));
        }
        if (canInfo) {
            lines.add(AeroCommandStyle.info("/" + cmd + " ping §8— §7ping the Aelion Cloud panel"));
            lines.add(AeroCommandStyle.info("/" + cmd + " servers list [--names] §8— §7list panel servers"));
            lines.add(AeroCommandStyle.info("/" + cmd + " modules §8— §7list modules and their state"));
        }
        if (canAdmin) {
            lines.add(AeroCommandStyle.info(
                    "/" + cmd + " modules reload <module> §8— §7read a module's settings again"));
            lines.add(AeroCommandStyle.info("/" + cmd + " kick <player> [message…] §8— §7kick a player"));
            lines.add(AeroCommandStyle.info(
                    "/" + cmd + " transfer <player> server=<id|name>|group=<id|name> §8— §7move a player"));
        }
        if (canSend) {
            lines.add(AeroCommandStyle.info(
                    "/" + cmd + " send <all|server:<name>|group:<name>> <target> §8— §7mass-transfer players"));
        }
        if (canDrain) {
            if (proxy) {
                lines.add(AeroCommandStyle.info(
                        "/" + cmd + " drain <server|group> [targetGroup] [countdownSec] §8— §7graceful drain"));
                lines.add(AeroCommandStyle.info(
                        "/" + cmd + " maintenance <on|off> [group] §8— §7toggle maintenance mode"));
            } else {
                lines.add(AeroCommandStyle.info(
                        "/" + cmd + " drain [targetGroup|cancel] [countdownSec] §8— §7graceful drain"));
                lines.add(AeroCommandStyle.info(
                        "/" + cmd + " maintenance <on|off> §8— §7toggle local maintenance mode"));
            }
        }
        if (canBroadcast) {
            lines.add(AeroCommandStyle.info(
                    "/" + cmd + " broadcast <chat|title|actionbar> <message> §8— §7broadcast announcement"));
        }
        if (proxy && canInfo) {
            lines.add(AeroCommandStyle.info("/" + cmd + " queue <leave|status> §8— §7manage auto-scale join queue"));
            lines.add(AeroCommandStyle.info("/" + cmd + " notify [on|off] §8— §7toggle fleet change chat"));
            lines.add(AeroCommandStyle.info("/" + cmd + " backends §8— §7list live proxy backends"));
        }
        if (proxy && canCreate) {
            lines.add(AeroCommandStyle.info(
                    "/" + cmd + " create-server name=<n> template=<tpl> §8— §7or software=+version="));
        }
        return lines;
    }

    public static List<String> formatStatus(AeroStatusSnapshot status, boolean proxy) {
        List<String> lines = new ArrayList<>();
        lines.add(AeroCommandStyle.success(
                AeroConstants.NAME + " §fv" + AeroVersion.VERSION
                        + " §8— §7Status (" + (proxy ? "proxy" : "backend") + ")"));

        String controlSummary;
        if (!status.controlEnabled()) {
            controlSummary = "disabled";
        } else {
            String bind = Strings.isBlank(status.controlBindAddress()) ? "(unknown)" : status.controlBindAddress();
            controlSummary = (status.controlListening() ? "§alistening" : "§cnot bound") + " §7(" + bind + ")";
        }
        lines.add(AeroCommandStyle.label("control", controlSummary));

        String panelSummary;
        if (!status.panelConfigured()) {
            panelSummary = "§e(not configured)";
        } else {
            String host = Strings.isBlank(status.panelHost()) ? "(configured)" : status.panelHost();
            String rtt = status.panelLastRttMillis() >= 0L
                    ? status.panelLastRttMillis() + "ms"
                    : "n/a";
            panelSummary = host + " §8| §7rtt: §f" + rtt;
        }
        lines.add(AeroCommandStyle.label("panel", panelSummary));

        String cacheAge = status.fleetCacheAgeMillis() >= 0L
                ? formatAge(status.fleetCacheAgeMillis())
                : "n/a";
        String etagSummary;
        double ratio = status.etagHitRatio();
        if (ratio < 0.0) {
            etagSummary = "n/a";
        } else {
            etagSummary = String.format(
                    Locale.ROOT,
                    "%.1f%% (%d/%d)",
                    ratio * 100.0,
                    status.fleetEtagHits(),
                    status.fleetTotalConditionalRequests());
        }
        lines.add(AeroCommandStyle.label(
                "fleet",
                status.registeredBackends() + " backend(s), "
                        + status.registeredGroups() + " group(s) §8| §7cache: §f" + cacheAge
                        + " §8| §7304: §f" + etagSummary));

        StringBuilder perf = new StringBuilder();
        if (status.tps1m() != null) {
            perf.append("TPS 1m §f").append(String.format(Locale.ROOT, "%.2f", status.tps1m().doubleValue()));
        }
        if (status.mspt() != null) {
            if (perf.length() > 0) {
                perf.append(" §8| §7");
            }
            perf.append("MSPT §f").append(String.format(Locale.ROOT, "%.2fms", status.mspt().doubleValue()));
        }
        if (status.heapUsedMb() != null && status.heapMaxMb() != null) {
            if (perf.length() > 0) {
                perf.append(" §8| §7");
            }
            perf.append("heap §f").append(status.heapUsedMb()).append("/").append(status.heapMaxMb()).append(" MB");
        }
        if (status.maxPlayers() > 0 || status.onlinePlayers() > 0) {
            if (perf.length() > 0) {
                perf.append(" §8| §7");
            }
            perf.append("players §f").append(status.onlinePlayers()).append("/").append(status.maxPlayers());
        }
        if (perf.length() > 0) {
            lines.add(AeroCommandStyle.label("runtime", perf.toString()));
        }

        StringBuilder state = new StringBuilder();
        if (status.draining()) {
            state.append("§cDRAINING");
            if (status.drainRemainingSeconds() > 0) {
                state.append(" (").append(status.drainRemainingSeconds()).append("s)");
            }
        } else {
            state.append("§aACTIVE");
        }
        if (proxy && status.drainingBackendsCount() > 0) {
            state.append(" §8| §7draining backends: §e").append(status.drainingBackendsCount());
        }
        if (Strings.isNotBlank(status.localState())) {
            state.append(" §8| §7localState: §f").append(status.localState());
        }
        if (status.localJoinable() != null) {
            state.append(" §8| §7localJoinable: §f").append(status.localJoinable());
        }
        lines.add(AeroCommandStyle.label("state", state.toString()));
        return lines;
    }

    public static List<String> formatModules(ModuleReport report) {
        List<String> lines = new ArrayList<>();
        if (!report.active()) {
            lines.add(AeroCommandStyle.info("This server has no modules."));
            return lines;
        }
        if (report.isStarting()) {
            lines.add(AeroCommandStyle.info("The modules are still starting."));
            return lines;
        }
        if (report.error() != null) {
            lines.add(AeroCommandStyle.error("No modules loaded: " + Strings.sanitizePlainChat(report.error(), 256)));
        } else if (report.modules().isEmpty()) {
            lines.add(AeroCommandStyle.info("The module list is empty."));
        }
        for (ModuleStatus module : report.modules()) {
            String line = module.getState().replace('_', ' ');
            if (module.getReason() == null) {
                line = "§a" + line;
            } else {
                line = "§c" + line + " §7(" + Strings.sanitizePlainChat(module.getReason(), 256) + "§7)";
            }
            String version = module.getVersion() == null ? "" : " " + module.getVersion();
            lines.add(AeroCommandStyle.label(module.getId() + version, line));
        }
        return lines;
    }

    public static String modulesUsage(boolean proxy) {
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.commandRoot(proxy) + " modules [reload <module>]");
    }

    public static String sendUsage(boolean proxy) {
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.commandRoot(proxy)
                        + " send <all|server:<name>|group:<name>> <target>");
    }

    public static String drainUsage(boolean proxy) {
        if (proxy) {
            return AeroCommandStyle.warn(
                    "Usage: /" + AeroConstants.commandRoot(true)
                            + " drain <server|group:<name>|self|cancel> [targetGroup] [countdownSec]");
        }
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.commandRoot(false)
                        + " drain [targetGroup|cancel] [countdownSec]");
    }

    public static String maintenanceUsage(boolean proxy) {
        if (proxy) {
            return AeroCommandStyle.warn(
                    "Usage: /" + AeroConstants.commandRoot(true)
                            + " maintenance <on|off> [group]");
        }
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.commandRoot(false)
                        + " maintenance <on|off>");
    }

    public static String broadcastUsage(boolean proxy) {
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.commandRoot(proxy)
                        + " broadcast <chat|title|actionbar> <message> §7(title supports title|subtitle)");
    }

    public static String queueUsage() {
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.COMMAND_PROXY_PRIMARY + " queue <leave|status>");
    }

    private static String formatAge(long ageMs) {
        if (ageMs < 1_000L) {
            return ageMs + "ms";
        }
        double seconds = ageMs / 1_000.0;
        if (seconds < 60.0) {
            return String.format(Locale.ROOT, "%.1fs", seconds);
        }
        long mins = (long) (seconds / 60.0);
        long remSec = ((long) seconds) % 60L;
        return mins + "m" + remSec + "s";
    }

    public static List<String> info(AeroConfig config) {
        List<String> lines = new ArrayList<>();
        lines.add(AeroCommandStyle.success(AeroConstants.NAME + " §fv" + AeroVersion.VERSION));
        lines.add(AeroCommandStyle.label(
                "server-id",
                config.serverId().isEmpty() ? "(not set)" : config.serverId()));
        lines.add(AeroCommandStyle.label(
                "panel",
                config.panelHostForDisplay().isEmpty() ? "(not set)" : config.panelHostForDisplay()));
        lines.add(AeroCommandStyle.label("panel configured", String.valueOf(config.isPanelConfigured())));
        lines.add(AeroCommandStyle.label(
                "panel insecure ssl", String.valueOf(config.panelInsecureSsl())));
        lines.add(AeroCommandStyle.label(
                "control",
                config.control().enabled()
                        ? "enabled (" + config.control().bind() + ":" + config.control().port() + ")"
                        : "disabled"));
        return lines;
    }

    public static String noPermission() {
        return AeroCommandStyle.error("You do not have permission for that.");
    }

    public static String notifyPlayerOnly() {
        return AeroCommandStyle.warn("Fleet notify is only available to players (not console).");
    }

    public static String notifyUsage(boolean proxy) {
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.commandRoot(proxy) + " notify [on|off]");
    }

    public static String notifyEnabled(boolean enabled) {
        return enabled
                ? AeroCommandStyle.success("Fleet notify on.")
                : AeroCommandStyle.info("Fleet notify off.");
    }

    public static String notifyUnavailable() {
        return AeroCommandStyle.error("Fleet notify is not available on this server.");
    }

    public static String unknownSubcommand(String sub, boolean proxy) {
        return AeroCommandStyle.error(
                "Unknown subcommand §f" + sub + "§c. Try §f/"
                        + AeroConstants.commandRoot(proxy) + " help§c.");
    }

    public static String proxyOnly(String feature) {
        return AeroCommandStyle.warn(feature + " is only available on proxy servers.");
    }

    public static String reloaded() {
        return AeroCommandStyle.success("Config reloaded.");
    }

    public static String reloadFailed(String detail) {
        return AeroCommandStyle.error("Reload failed: " + sanitizeChatDetail(detail, 160));
    }

    public static String panelNotConfigured() {
        return AeroCommandStyle.warn(
                "Panel not configured. Set §fpanelUrl§e, §fserverId§e, and §ftoken§e in §faero.ae§e.");
    }

    public static String pingOk(boolean ok, String version) {
        StringBuilder sb = new StringBuilder("Panel health ok=").append(ok);
        String safeVersion = Strings.sanitizePlainChat(version, 64);
        if (Strings.isNotBlank(safeVersion)) {
            sb.append(" version=").append(safeVersion);
        }
        return AeroCommandStyle.success(sb.toString());
    }

    public static String pingReachable(String name, String status) {
        return AeroCommandStyle.success(
                "Panel reachable. server=" + safeField(name) + " status=" + safeField(status));
    }

    public static String pingHttpError(int statusCode, String bodySummary) {
        // Do not reflect raw upstream Panel HTTP response bodies into player chat.
        return AeroCommandStyle.error("Panel error HTTP " + statusCode);
    }

    public static String pingFailed(String detail) {
        return AeroCommandStyle.error("Panel ping failed: " + sanitizeChatDetail(detail, 160));
    }

    public static String createUsageServer() {
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.COMMAND_PROXY_PRIMARY
                        + " create-server name=<name> template=<template>"
                        + " §8|§e name=<name> software=<sw> version=<ver> [memory=] [role=backend]");
    }

    public static String createServerOk(String id, String name, String status) {
        return AeroCommandStyle.success(
                "Created server §f" + safeField(name) + "§a (" + safeField(id) + ") status=" + safeField(status));
    }

    public static String serversUsage(boolean proxy) {
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.commandRoot(proxy) + " servers list [--names]");
    }

    public static String kickUsage(boolean proxy) {
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.commandRoot(proxy) + " kick <player> [message…]");
    }

    public static String transferUsage(boolean proxy) {
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.commandRoot(proxy)
                        + " transfer <player> server=<id|name> | group=<id|name>");
    }

    public static String kickOk(String playerName) {
        return AeroCommandStyle.success("Kicked §f" + nullToDash(playerName) + "§a.");
    }

    public static String playerOffline(String playerName) {
        return AeroCommandStyle.error("Player §f" + nullToDash(playerName) + "§c is not online.");
    }

    public static String transferOk(String playerName, String target) {
        return AeroCommandStyle.success(
                "Transferring §f" + nullToDash(playerName) + "§a → §f" + nullToDash(target) + "§a.");
    }

    public static String transferFailed(String playerName) {
        return AeroCommandStyle.error(
                "Transfer failed for §f" + nullToDash(playerName)
                        + "§c (offline, unknown target, or Connect failed).");
    }

    public static String backendsUsage() {
        return AeroCommandStyle.warn(
                "Usage: /" + AeroConstants.COMMAND_PROXY_PRIMARY + " backends [list]");
    }

    public static List<String> formatServerList(
            List<com.aelion.aero.common.api.ServerInfoResponse> servers, boolean namesOnly) {
        List<String> lines = new ArrayList<>();
        if (servers == null || servers.isEmpty()) {
            lines.add(AeroCommandStyle.info("No servers found."));
            lines.add(AeroCommandStyle.info("Showing 0 server(s)"));
            return lines;
        }
        for (com.aelion.aero.common.api.ServerInfoResponse server : servers) {
            String name = safeField(server.getName());
            String id = safeField(server.getId());
            if (namesOnly) {
                lines.add(AeroCommandStyle.info(name + " §8|§7 " + id));
            } else {
                String status = safeField(server.getLiveStatus() != null ? server.getLiveStatus() : server.getStatus());
                String software = safeField(server.getSoftware());
                lines.add(AeroCommandStyle.info(
                        name + " §8|§7 " + status + " §8|§7 " + software + " §8|§7 " + id));
            }
        }
        lines.add(AeroCommandStyle.info("Showing " + servers.size() + " server(s)"));
        return lines;
    }

    public static List<String> formatBackendList(List<BackendEntry> backends) {
        List<String> lines = new ArrayList<>();
        if (backends == null || backends.isEmpty()) {
            lines.add(AeroCommandStyle.info("No live backends."));
            lines.add(AeroCommandStyle.info("Showing 0 backend(s)"));
            return lines;
        }
        for (BackendEntry entry : backends) {
            String role = entry.getRole() == null ? "backend" : entry.getRole().wire();
            lines.add(AeroCommandStyle.info(
                    safeField(entry.getName())
                            + " §8|§7 "
                            + safeField(entry.getAddress())
                            + " §8|§7 "
                            + role));
        }
        lines.add(AeroCommandStyle.info("Showing " + backends.size() + " backend(s)"));
        return lines;
    }

    private static String safeField(String value) {
        String clean = Strings.sanitizePlainChat(value, 64);
        return Strings.isBlank(clean) ? "-" : clean;
    }

    private static String sanitizeChatDetail(String value, int maxLen) {
        String clean = Strings.sanitizePlainChat(value, maxLen);
        return Strings.isBlank(clean) ? "unknown error" : clean;
    }

    private static String nullToDash(String value) {
        return Strings.isBlank(value) ? "-" : value;
    }

    private static String nullToMessage(String detail) {
        return Strings.isBlank(detail) ? "unknown error" : detail;
    }

    private static String truncate(String body, int max) {
        String trimmed = body.replace('\n', ' ').trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max) + "...";
    }
}
