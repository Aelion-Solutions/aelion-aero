package com.aelion.aero.bukkit;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.bukkit.event.AeroDrainEvent;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.ControlDrainRequest;
import com.aelion.aero.common.control.ControlDrainResponse;
import com.aelion.aero.common.fleet.FleetTransferResolver;
import com.aelion.aero.common.util.Strings;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Manages graceful backend drain: rejects new logins immediately, broadcasts countdown chat/title
 * warnings, and cleanly evacuates remaining players to healthy siblings/lobbies.
 */
final class BukkitDrainManager implements Listener {

    private static final int DEFAULT_COUNTDOWN_SECONDS = 10;
    private static final String DEFAULT_DENY_MESSAGE =
            ChatColor.YELLOW + "This server is restarting. Please connect again shortly.";
    private static final String DEFAULT_WARNING_TEMPLATE =
            ChatColor.GOLD + "[Aero] " + ChatColor.YELLOW
                    + "Server draining in " + ChatColor.WHITE + "{seconds}s"
                    + ChatColor.YELLOW + " — transferring you shortly...";
    private static final String DEFAULT_KICK_MESSAGE =
            ChatColor.YELLOW + "Server is restarting.";

    private static final Method SEND_TITLE_5 = findSendTitle(String.class, String.class, int.class, int.class, int.class);
    private static final Method SEND_TITLE_2 = findSendTitle(String.class, String.class);

    private final JavaPlugin plugin;
    private final Logger logger;
    private final AtomicReference<AeroConfig> configRef;
    private final Supplier<BukkitFleetService> fleetSupplier;
    private final Runnable onDrainStateChanged;

    private final AtomicBoolean draining = new AtomicBoolean(false);
    private final AtomicInteger remainingSeconds = new AtomicInteger(0);
    private volatile String denyMessage = DEFAULT_DENY_MESSAGE;
    private volatile String currentReason = "";
    private volatile String currentTargetGroup;
    private volatile BukkitShutdownMessageHandler shutdownMessageHandler;
    private BukkitTask countdownTask;

    BukkitDrainManager(
            JavaPlugin plugin,
            AtomicReference<AeroConfig> configRef,
            Supplier<BukkitFleetService> fleetSupplier,
            Runnable onDrainStateChanged
    ) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.configRef = configRef;
        this.fleetSupplier = fleetSupplier;
        this.onDrainStateChanged = onDrainStateChanged;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    void setShutdownMessageHandler(BukkitShutdownMessageHandler shutdownMessageHandler) {
        this.shutdownMessageHandler = shutdownMessageHandler;
    }

    boolean isDraining() {
        return draining.get();
    }

    int remainingSeconds() {
        return remainingSeconds.get();
    }

    ControlDrainResponse status(int onlinePlayers) {
        boolean active = draining.get();
        return ControlDrainResponse.of(
                active,
                onlinePlayers,
                active ? remainingSeconds.get() : 0,
                null,
                active ? "draining" : "idle"
        );
    }

    /**
     * Must be invoked on the Bukkit primary thread.
     */
    synchronized ControlDrainResponse handleDrainOnMainThread(ControlDrainRequest request) {
        ControlDrainRequest req = request == null ? new ControlDrainRequest() : request;
        if (req.isCancel()) {
            cancelCountdown();
            boolean wasDraining = draining.getAndSet(false);
            remainingSeconds.set(0);
            String cancelReason = Strings.isBlank(req.getReason()) ? "cancelled" : req.getReason().trim();
            currentReason = "";
            currentTargetGroup = null;
            notifyStateChanged();
            if (wasDraining) {
                fireDrainEvent(false, cancelReason, 0, null);
            }
            logger.info("Graceful drain cancelled");
            return ControlDrainResponse.of(false, Bukkit.getOnlinePlayers().size(), 0, null, "drain cancelled");
        }

        cancelCountdown();
        draining.set(true);
        final int countdown = req.countdownSecondsOrDefault(DEFAULT_COUNTDOWN_SECONDS);
        remainingSeconds.set(countdown);
        final String template = Strings.isBlank(req.getMessage())
                ? DEFAULT_WARNING_TEMPLATE
                : Strings.sanitizeMessage(req.getMessage().trim(), 512, false);
        final boolean customKickProvided = !Strings.isBlank(req.getKickMessage());
        final String kickReason = customKickProvided
                ? Strings.sanitizeMessage(req.getKickMessage().trim(), 512, false)
                : DEFAULT_KICK_MESSAGE;
        final String eventReason = Strings.isNotBlank(req.getReason())
                ? Strings.sanitizeMessage(req.getReason().trim(), 512, false)
                : (Strings.isNotBlank(req.getMessage())
                        ? Strings.sanitizeMessage(req.getMessage().trim(), 512, false)
                        : "drain");
        BukkitShutdownMessageHandler handler = shutdownMessageHandler;
        this.denyMessage = customKickProvided
                ? kickReason
                : (handler != null ? handler.formatDrainDenyLegacy(kickReason) : kickReason);
        final String targetServer = Strings.isBlank(req.getTargetServer()) ? null : req.getTargetServer().trim();
        final String targetGroup = Strings.isBlank(req.getTargetGroup()) ? null : req.getTargetGroup().trim();
        this.currentReason = eventReason;
        this.currentTargetGroup = targetGroup;
        final boolean showTitle = req.shouldBroadcastTitle();
        final boolean shutdownAfter = req.shouldShutdownAfterDrain();

        notifyStateChanged();
        fireDrainEvent(true, eventReason, countdown, targetGroup);
        logger.info("Graceful drain started (countdown=" + countdown + "s, online="
                + Bukkit.getOnlinePlayers().size() + ")");

        if (countdown <= 0 || Bukkit.getOnlinePlayers().isEmpty()) {
            evacuateAll(targetServer, targetGroup, kickReason, customKickProvided, shutdownAfter);
            return ControlDrainResponse.of(true, Bukkit.getOnlinePlayers().size(), 0, null, "evacuated");
        }

        broadcastCountdown(countdown, template, showTitle);
        countdownTask = Bukkit.getScheduler().runTaskTimer(plugin, new Runnable() {
            @Override
            public void run() {
                if (!draining.get()) {
                    cancelCountdown();
                    return;
                }
                if (Bukkit.getOnlinePlayers().isEmpty()) {
                    remainingSeconds.set(0);
                    cancelCountdown();
                    if (shutdownAfter) {
                        scheduleShutdown();
                    }
                    return;
                }
                int left = remainingSeconds.decrementAndGet();
                if (left <= 0) {
                    remainingSeconds.set(0);
                    cancelCountdown();
                    evacuateAll(targetServer, targetGroup, kickReason, customKickProvided, shutdownAfter);
                    return;
                }
                if (shouldAnnounce(left)) {
                    broadcastCountdown(left, template, showTitle);
                }
            }
        }, 20L, 20L);

        return ControlDrainResponse.of(
                true,
                Bukkit.getOnlinePlayers().size(),
                countdown,
                null,
                "drain started"
        );
    }

    synchronized void stop() {
        cancelCountdown();
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLogin(PlayerLoginEvent event) {
        if (draining.get()) {
            event.disallow(PlayerLoginEvent.Result.KICK_OTHER, denyMessage);
        }
    }

    private void evacuateAll(
            String targetServer,
            String targetGroup,
            String kickReason,
            boolean customKickProvided,
            boolean shutdownAfter
    ) {
        Collection<? extends Player> online = new ArrayList<Player>(Bukkit.getOnlinePlayers());
        if (online.isEmpty()) {
            if (shutdownAfter) {
                scheduleShutdown();
            }
            return;
        }
        BukkitFleetService fleet = fleetSupplier == null ? null : fleetSupplier.get();
        AeroConfig cfg = configRef == null ? null : configRef.get();
        String selfId = cfg == null ? "" : cfg.serverId();
        Map<String, Integer> virtualAdded = new HashMap<String, Integer>();
        BukkitShutdownMessageHandler handler = shutdownMessageHandler;

        int transferred = 0;
        int kicked = 0;
        for (Player player : online) {
            if (player == null || !player.isOnline()) {
                continue;
            }
            String destProxy = selectDestination(fleet, selfId, targetServer, targetGroup, virtualAdded);
            boolean sent = destProxy != null && fleet != null && fleet.connectPlayer(player.getUniqueId(), destProxy);
            if (sent) {
                transferred++;
                Integer prev = virtualAdded.get(destProxy);
                virtualAdded.put(destProxy, Integer.valueOf((prev == null ? 0 : prev.intValue()) + 1));
            } else {
                if (!customKickProvided && handler != null) {
                    handler.kickPlayerForShutdown(player, true, kickReason);
                } else {
                    player.kickPlayer(kickReason);
                }
                kicked++;
            }
        }
        logger.info("Drain evacuation complete: transferred=" + transferred + " kicked=" + kicked);
        if (shutdownAfter) {
            scheduleShutdown();
        }
    }

    private void scheduleShutdown() {
        BukkitShutdownMessageHandler handler = shutdownMessageHandler;
        if (handler != null) {
            handler.markShutdownRequested();
        }
        if (!plugin.isEnabled()) {
            return;
        }
        // Delay 20 ticks so BungeeCord Connect plugin messages flush before JVM shutdown.
        Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
            @Override
            public void run() {
                Bukkit.getServer().shutdown();
            }
        }, 20L);
    }

    private static String selectDestination(
            BukkitFleetService fleet,
            String selfServerId,
            String explicitServer,
            String explicitGroup,
            Map<String, Integer> virtualAdded
    ) {
        if (fleet == null) {
            return null;
        }
        List<FleetServerSnapshot> servers = fleet.listServers();
        List<FleetGroupSnapshot> groups = fleet.listGroups();

        if (Strings.isNotBlank(explicitServer)) {
            FleetServerSnapshot resolved = FleetTransferResolver.findServer(servers, explicitServer);
            if (resolved != null && !isSelf(resolved, selfServerId)) {
                return FleetTransferResolver.proxyNameOf(resolved);
            }
            return explicitServer;
        }

        if (Strings.isNotBlank(explicitGroup)) {
            FleetGroupSnapshot group = FleetTransferResolver.findGroup(groups, explicitGroup);
            String picked = pickBalancedNonSelf(group == null ? null : group.members(), selfServerId, virtualAdded);
            if (picked != null) {
                return picked;
            }
        }

        // Prefer a healthy sibling in our own group if we can identify our group.
        FleetServerSnapshot self = Strings.isBlank(selfServerId)
                ? null
                : FleetTransferResolver.findServer(servers, selfServerId);
        if (self != null && Strings.isNotBlank(self.groupId())) {
            FleetGroupSnapshot ownGroup = FleetTransferResolver.findGroup(groups, self.groupId());
            String sibling = pickBalancedNonSelf(ownGroup == null ? null : ownGroup.members(), selfServerId, virtualAdded);
            if (sibling != null) {
                return sibling;
            }
        }

        // Fall back to any healthy lobby/hub server in the fleet.
        List<FleetServerSnapshot> lobbies = new ArrayList<FleetServerSnapshot>();
        List<FleetServerSnapshot> others = new ArrayList<FleetServerSnapshot>();
        for (FleetServerSnapshot s : servers) {
            if (s == null || isSelf(s, selfServerId) || !s.joinable()) {
                continue;
            }
            String lowerName = s.name() == null ? "" : s.name().toLowerCase(Locale.ROOT);
            String lowerGroup = s.groupName() == null ? "" : s.groupName().toLowerCase(Locale.ROOT);
            if (lowerName.contains("lobby") || lowerName.contains("hub")
                    || lowerGroup.contains("lobby") || lowerGroup.contains("hub")) {
                lobbies.add(s);
            } else {
                others.add(s);
            }
        }
        String lobby = pickBalancedNonSelf(lobbies, selfServerId, virtualAdded);
        if (lobby != null) {
            return lobby;
        }
        return pickBalancedNonSelf(others, selfServerId, virtualAdded);
    }

    private static String pickBalancedNonSelf(
            List<FleetServerSnapshot> candidates,
            String selfServerId,
            final Map<String, Integer> virtualAdded
    ) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        List<FleetServerSnapshot> eligible = new ArrayList<FleetServerSnapshot>();
        for (FleetServerSnapshot s : candidates) {
            if (s == null || isSelf(s, selfServerId) || !s.joinable()) {
                continue;
            }
            String proxy = FleetTransferResolver.proxyNameOf(s);
            if (Strings.isBlank(proxy)) {
                continue;
            }
            int effective = effectivePlayers(s, proxy, virtualAdded);
            if (s.maxPlayers() > 0 && effective >= s.maxPlayers()) {
                continue;
            }
            eligible.add(s);
        }
        if (eligible.isEmpty()) {
            return null;
        }
        eligible.sort(new Comparator<FleetServerSnapshot>() {
            @Override
            public int compare(FleetServerSnapshot a, FleetServerSnapshot b) {
                String pa = FleetTransferResolver.proxyNameOf(a);
                String pb = FleetTransferResolver.proxyNameOf(b);
                int cmp = Integer.compare(effectivePlayers(a, pa, virtualAdded), effectivePlayers(b, pb, virtualAdded));
                if (cmp != 0) {
                    return cmp;
                }
                return String.CASE_INSENSITIVE_ORDER.compare(pa == null ? "" : pa, pb == null ? "" : pb);
            }
        });
        return FleetTransferResolver.proxyNameOf(eligible.get(0));
    }

    private static int effectivePlayers(FleetServerSnapshot s, String proxy, Map<String, Integer> virtualAdded) {
        Integer delta = proxy == null ? null : virtualAdded.get(proxy);
        return s.currentPlayers() + (delta == null ? 0 : delta.intValue());
    }

    private static boolean isSelf(FleetServerSnapshot s, String selfServerId) {
        return Strings.isNotBlank(selfServerId) && selfServerId.equals(s.id());
    }

    private static boolean shouldAnnounce(int secondsLeft) {
        return secondsLeft <= 5 || (secondsLeft % 10 == 0);
    }

    private static void broadcastCountdown(int secondsLeft, String template, boolean showTitle) {
        String rendered = template.replace("{seconds}", String.valueOf(secondsLeft));
        String title = ChatColor.GOLD + "Server Restarting";
        String subtitle = ChatColor.YELLOW + "Transferring in " + ChatColor.WHITE + secondsLeft + "s";
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player == null || !player.isOnline()) {
                continue;
            }
            player.sendMessage(rendered);
            if (showTitle) {
                sendTitleCompat(player, title, subtitle);
            }
        }
    }

    private static void sendTitleCompat(Player player, String title, String subtitle) {
        try {
            if (SEND_TITLE_5 != null) {
                SEND_TITLE_5.invoke(player, title, subtitle, Integer.valueOf(5), Integer.valueOf(25), Integer.valueOf(5));
            } else if (SEND_TITLE_2 != null) {
                SEND_TITLE_2.invoke(player, title, subtitle);
            }
        } catch (Throwable ignored) {
            // Chat message was already sent
        }
    }

    private static Method findSendTitle(Class<?>... params) {
        try {
            return Player.class.getMethod("sendTitle", params);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private synchronized void cancelCountdown() {
        if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
    }

    private void notifyStateChanged() {
        if (onDrainStateChanged != null) {
            try {
                onDrainStateChanged.run();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
    }

    private void fireDrainEvent(boolean isDraining, String reason, int countdownSec, String targetGroup) {
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            plugin.getServer().getPluginManager().callEvent(
                    new AeroDrainEvent(isDraining, reason, countdownSec, targetGroup));
        } catch (RuntimeException ignored) {
            // Event listener failure must not abort drain flow.
        }
    }
}
