package com.aelion.aero.bukkit;

import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.ShutdownMessageFormatter;
import com.aelion.aero.common.control.ShutdownMessagePolicy;
import com.aelion.aero.common.util.Strings;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Replaces vanilla backend shutdown/restart kick messages with Aero's configured safe MiniMessage
 * templates while strictly preserving custom plugin kicks, bans, anti-cheat kicks, and customized
 * {@code spigot.yml} / {@code bukkit.yml} restart messages.
 */
final class BukkitShutdownMessageHandler implements Listener {

    private static final String FALLBACK_SERVER_LABEL = "This server";

    private static final Method SERVER_IS_STOPPING = findMethod(Server.class, "isStopping");
    private static final Method SERVER_GET_SHUTDOWN_MESSAGE = findMethod(Server.class, "getShutdownMessage");
    private static final Method KICK_EVENT_GET_CAUSE = findMethod(PlayerKickEvent.class, "getCause");
    private static final Method KICK_EVENT_REASON_GET;
    private static final Method KICK_EVENT_REASON_SET;
    private static final Method PLAYER_KICK_COMPONENT;
    private static final Object PLAIN_SERIALIZER;
    private static final Method PLAIN_SERIALIZE;

    static {
        Method reasonGet = null;
        Method reasonSet = null;
        Method playerKickComp = null;
        Object plainSerializer = null;
        Method plainSerialize = null;
        try {
            Class<?> componentClass = Class.forName("net.kyori.adventure.text.Component");
            reasonGet = findMethod(PlayerKickEvent.class, "reason");
            reasonSet = findMethod(PlayerKickEvent.class, "reason", componentClass);
            playerKickComp = findMethod(Player.class, "kick", componentClass);
            Class<?> plainClass = Class.forName(
                    "net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer");
            plainSerializer = plainClass.getMethod("plainText").invoke(null);
            plainSerialize = plainClass.getMethod("serialize", componentClass);
        } catch (Throwable ignored) {
            reasonGet = null;
            reasonSet = null;
            playerKickComp = null;
            plainSerializer = null;
            plainSerialize = null;
        }
        KICK_EVENT_REASON_GET = reasonGet;
        KICK_EVENT_REASON_SET = reasonSet;
        PLAYER_KICK_COMPONENT = playerKickComp;
        PLAIN_SERIALIZER = plainSerializer;
        PLAIN_SERIALIZE = plainSerialize;
    }

    private final JavaPlugin plugin;
    private final AtomicReference<AeroConfig> configRef;
    private final Supplier<BukkitFleetService> fleetSupplier;
    private final BooleanSupplier drainingSupplier;
    private final AtomicBoolean shutdownRequested = new AtomicBoolean(false);
    private final ThreadLocal<Boolean> dispatchingAeroKick = new ThreadLocal<Boolean>();

    BukkitShutdownMessageHandler(
            JavaPlugin plugin,
            AtomicReference<AeroConfig> configRef,
            Supplier<BukkitFleetService> fleetSupplier,
            BooleanSupplier drainingSupplier
    ) {
        this.plugin = plugin;
        this.configRef = configRef;
        this.fleetSupplier = fleetSupplier;
        this.drainingSupplier = drainingSupplier;
        if (plugin != null && plugin.getServer() != null && plugin.getServer().getPluginManager() != null) {
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
        }
    }

    void markShutdownRequested() {
        shutdownRequested.set(true);
    }

    void unregister() {
        HandlerList.unregisterAll(this);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerKick(PlayerKickEvent event) {
        handleKickEvent(event, resolveCauseName(event), isServerStopping());
    }

    void handleKickEvent(PlayerKickEvent event, String causeName, boolean serverStopping) {
        if (event == null || Boolean.TRUE.equals(dispatchingAeroKick.get())) {
            return;
        }
        AeroConfig cfg = configRef == null ? null : configRef.get();
        AeroConfig.ShutdownMessagesConfig msgCfg = cfg == null ? null : cfg.shutdownMessages();
        if (msgCfg == null || !msgCfg.enabled()) {
            return;
        }
        boolean causeIsShutdown = isShutdownCause(causeName);
        boolean draining = drainingSupplier != null && drainingSupplier.getAsBoolean();
        if (causeName != null && !causeIsShutdown) {
            // Explicit non-shutdown Paper cause (BANNED, KICK_COMMAND, FLYING_PLAYER, etc.).
            // Only allow UNKNOWN/PLUGIN if server is actively stopping.
            if (!serverStopping || (!"UNKNOWN".equals(causeName) && !"PLUGIN".equals(causeName))) {
                return;
            }
        }

        String plainReason = extractPlainReason(event);
        if (!causeIsShutdown && !serverStopping) {
            // Legacy Bukkit (no Cause enum): only treat non-blank vanilla shutdown strings as
            // shutdown kicks unless drain or Aero shutdown is explicitly active.
            if (!draining && !shutdownRequested.get()) {
                if (Strings.isBlank(plainReason) || !ShutdownMessagePolicy.isVanillaShutdownReason(plainReason)) {
                    return;
                }
            }
        }

        if (!ShutdownMessagePolicy.shouldReplaceReason(plainReason, msgCfg)) {
            return;
        }

        String template = selectBackendTemplate(msgCfg, draining);
        if (Strings.isBlank(template)) {
            return;
        }

        String serverName = resolveServerName(cfg);
        applyKickReason(event, template, serverName, plainReason, msgCfg.networkName());
    }

    /**
     * Runs at the start of {@link BukkitAeroBootstrap#disable()} right before vanilla
     * {@code "Server closed"} disconnects remaining players. Preserves any custom
     * {@code bukkit.yml} / {@code spigot.yml} shutdown message when
     * {@code shutdown-messages.preserve-custom-reasons} is {@code true}.
     */
    void onServerDisable() {
        AeroConfig cfg = configRef == null ? null : configRef.get();
        AeroConfig.ShutdownMessagesConfig msgCfg = cfg == null ? null : cfg.shutdownMessages();
        if (msgCfg == null || !msgCfg.enabled()) {
            return;
        }
        // On Paper (where Server#isStopping exists), avoid kicking players if only the plugin
        // is being unloaded/reloaded while the server stays up.
        if (SERVER_IS_STOPPING != null && !isServerStopping() && !shutdownRequested.get()) {
            return;
        }
        if (Bukkit.getServer() == null) {
            return;
        }
        Collection<? extends Player> online = new ArrayList<Player>(Bukkit.getOnlinePlayers());
        if (online.isEmpty()) {
            return;
        }
        String serverShutdownMsg = getServerShutdownMessage();
        if (!ShutdownMessagePolicy.shouldReplaceReason(serverShutdownMsg, msgCfg)) {
            return;
        }
        boolean draining = drainingSupplier != null && drainingSupplier.getAsBoolean();
        String template = selectBackendTemplate(msgCfg, draining);
        if (Strings.isBlank(template)) {
            return;
        }
        String serverName = resolveServerName(cfg);
        dispatchingAeroKick.set(Boolean.TRUE);
        try {
            for (Player player : online) {
                if (player != null && player.isOnline()) {
                    kickPlayerWithTemplate(player, template, serverName, serverShutdownMsg, msgCfg.networkName());
                }
            }
        } finally {
            dispatchingAeroKick.remove();
        }
    }

    /**
     * Kicks a single player during Aero-initiated shutdown or drain evacuation, using the
     * configured shutdown template when enabled, or {@code fallbackLegacyReason} otherwise.
     */
    void kickPlayerForShutdown(Player player, boolean draining, String fallbackLegacyReason) {
        if (player == null || !player.isOnline()) {
            return;
        }
        AeroConfig cfg = configRef == null ? null : configRef.get();
        AeroConfig.ShutdownMessagesConfig msgCfg = cfg == null ? null : cfg.shutdownMessages();
        String template = msgCfg == null ? "" : selectBackendTemplate(msgCfg, draining);
        dispatchingAeroKick.set(Boolean.TRUE);
        try {
            if (!Strings.isBlank(template)) {
                kickPlayerWithTemplate(player, template, resolveServerName(cfg), "", msgCfg.networkName());
            } else {
                player.kickPlayer(fallbackLegacyReason);
            }
        } finally {
            dispatchingAeroKick.remove();
        }
    }

    /**
     * Renders the configured maintenance-drain login deny message as legacy text, or returns
     * {@code fallbackLegacy} when disabled.
     */
    String formatDrainDenyLegacy(String fallbackLegacy) {
        AeroConfig cfg = configRef == null ? null : configRef.get();
        AeroConfig.ShutdownMessagesConfig msgCfg = cfg == null ? null : cfg.shutdownMessages();
        if (msgCfg == null || !msgCfg.isMaintenanceDrainEnabled()) {
            return fallbackLegacy;
        }
        String formatted = ShutdownMessageFormatter.formatLegacy(
                msgCfg.maintenanceDrain(),
                resolveServerName(cfg),
                "",
                "",
                msgCfg.networkName(),
                BukkitBroadcastDispatcher.supportsLegacyHex());
        return Strings.isBlank(formatted) ? fallbackLegacy : formatted;
    }

    private static String selectBackendTemplate(AeroConfig.ShutdownMessagesConfig msgCfg, boolean draining) {
        if (draining && msgCfg.isMaintenanceDrainEnabled()) {
            return msgCfg.maintenanceDrain();
        }
        if (msgCfg.isBackendNoLobbyEnabled()) {
            return msgCfg.backendNoLobby();
        }
        return "";
    }

    private static void applyKickReason(
            PlayerKickEvent event,
            String template,
            String serverName,
            String originalReason,
            String networkName
    ) {
        if (KICK_EVENT_REASON_SET != null && BukkitBroadcastDispatcher.hasAdventureMiniMessage()) {
            String mini = ShutdownMessageFormatter.formatMiniMessage(
                    template, serverName, "", originalReason, networkName);
            Object component = BukkitBroadcastDispatcher.deserializeSafeMiniMessage(mini);
            if (component != null) {
                try {
                    KICK_EVENT_REASON_SET.invoke(event, component);
                    return;
                } catch (Throwable ignored) {
                    // fall back to legacy setReason
                }
            }
        }
        String legacy = ShutdownMessageFormatter.formatLegacy(
                template, serverName, "", originalReason, networkName, BukkitBroadcastDispatcher.supportsLegacyHex());
        event.setReason(legacy);
    }

    private static void kickPlayerWithTemplate(
            Player player,
            String template,
            String serverName,
            String originalReason,
            String networkName
    ) {
        if (PLAYER_KICK_COMPONENT != null && BukkitBroadcastDispatcher.hasAdventureMiniMessage()) {
            String mini = ShutdownMessageFormatter.formatMiniMessage(
                    template, serverName, "", originalReason, networkName);
            Object component = BukkitBroadcastDispatcher.deserializeSafeMiniMessage(mini);
            if (component != null) {
                try {
                    PLAYER_KICK_COMPONENT.invoke(player, component);
                    return;
                } catch (Throwable ignored) {
                    // fall back to legacy kickPlayer
                }
            }
        }
        String legacy = ShutdownMessageFormatter.formatLegacy(
                template, serverName, "", originalReason, networkName, BukkitBroadcastDispatcher.supportsLegacyHex());
        player.kickPlayer(legacy);
    }

    private String resolveServerName(AeroConfig cfg) {
        String selfId = cfg == null ? "" : cfg.serverId();
        BukkitFleetService fleet = fleetSupplier == null ? null : fleetSupplier.get();
        if (fleet != null && Strings.isNotBlank(selfId)) {
            List<FleetServerSnapshot> servers = fleet.cache().listServers();
            for (FleetServerSnapshot s : servers) {
                if (s != null && selfId.equals(s.id())) {
                    if (Strings.isNotBlank(s.proxyName())) {
                        return s.proxyName().trim();
                    }
                    if (Strings.isNotBlank(s.name())) {
                        return s.name().trim();
                    }
                }
            }
        }
        if (Strings.isNotBlank(selfId)) {
            return selfId.trim();
        }
        return FALLBACK_SERVER_LABEL;
    }

    private boolean isServerStopping() {
        if (shutdownRequested.get()) {
            return true;
        }
        if (SERVER_IS_STOPPING == null || Bukkit.getServer() == null) {
            return false;
        }
        try {
            Object res = SERVER_IS_STOPPING.invoke(Bukkit.getServer());
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String getServerShutdownMessage() {
        if (SERVER_GET_SHUTDOWN_MESSAGE == null || Bukkit.getServer() == null) {
            return "";
        }
        try {
            Object res = SERVER_GET_SHUTDOWN_MESSAGE.invoke(Bukkit.getServer());
            return res == null ? "" : res.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isShutdownCause(String causeName) {
        return "RESTART_COMMAND".equals(causeName) || "STOP".equals(causeName);
    }

    private static String resolveCauseName(PlayerKickEvent event) {
        if (KICK_EVENT_GET_CAUSE == null || event == null) {
            return null;
        }
        try {
            Object cause = KICK_EVENT_GET_CAUSE.invoke(event);
            return cause instanceof Enum ? ((Enum<?>) cause).name() : (cause == null ? null : cause.toString());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractPlainReason(PlayerKickEvent event) {
        if (KICK_EVENT_REASON_GET != null && PLAIN_SERIALIZER != null && PLAIN_SERIALIZE != null) {
            try {
                Object comp = KICK_EVENT_REASON_GET.invoke(event);
                if (comp != null) {
                    Object plain = PLAIN_SERIALIZE.invoke(PLAIN_SERIALIZER, comp);
                    if (plain != null) {
                        return plain.toString();
                    }
                }
            } catch (Throwable ignored) {
                // fall back to event.getReason()
            }
        }
        String raw = event.getReason();
        return raw == null ? "" : raw;
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
