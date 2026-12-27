package com.aelion.aero.bukkit;

import com.aelion.aero.common.control.BroadcastText;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.control.ControlBroadcastResponse;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Collection;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Dispatches {@link ControlBroadcastRequest} on Paper/Bukkit:
 * uses native Adventure MiniMessage + Title + ActionBar when available (Paper 1.18+),
 * and falls back cleanly to legacy {@code §} / Spigot APIs on Bukkit 1.8–1.17.
 *
 * <p>Always marshals player sends onto the Bukkit primary thread with bounded timeout and
 * {@link JavaPlugin#isEnabled()} guard.
 */
final class BukkitBroadcastDispatcher {

    private static final long SYNC_TIMEOUT_SECONDS = 5L;

    // Adventure MiniMessage reflection handles (null on Bukkit/Spigot 1.8-1.17 without MiniMessage)
    private static final Object MINI_MESSAGE;
    private static final Method MINI_DESERIALIZE;
    private static final Method PLAYER_SEND_COMPONENT;
    private static final Method PLAYER_SEND_ACTIONBAR;
    private static final Method TITLE_TIMES;
    private static final Method TITLE_CREATE;
    private static final Method PLAYER_SHOW_TITLE;

    // Legacy fallbacks
    private static final Method SEND_TITLE_5 =
            findMethod(Player.class, "sendTitle", String.class, String.class, int.class, int.class, int.class);
    private static final Method SEND_TITLE_2 =
            findMethod(Player.class, "sendTitle", String.class, String.class);
    private static final Object SPIGOT_ACTION_BAR_TYPE;
    private static final Method SPIGOT_FROM_LEGACY;
    private static final Method SPIGOT_SEND_MESSAGE;
    private static final boolean SUPPORTS_LEGACY_HEX;

    static {
        Object miniInstance = null;
        Method miniDeser = null;
        Method sendComp = null;
        Method sendBar = null;
        Method titleTimes = null;
        Method titleCreate = null;
        Method showTitle = null;
        try {
            Class<?> miniClass = Class.forName("net.kyori.adventure.text.minimessage.MiniMessage");
            Class<?> componentClass = Class.forName("net.kyori.adventure.text.Component");
            miniInstance = buildSafeMiniMessage(miniClass);
            if (miniInstance != null) {
                miniDeser = miniClass.getMethod("deserialize", String.class);
                sendComp = Player.class.getMethod("sendMessage", componentClass);
                sendBar = findMethod(Player.class, "sendActionBar", componentClass);
                try {
                    Class<?> titleClass = Class.forName("net.kyori.adventure.title.Title");
                    Class<?> timesClass = Class.forName("net.kyori.adventure.title.Title$Times");
                    titleTimes = timesClass.getMethod("times", Duration.class, Duration.class, Duration.class);
                    titleCreate = titleClass.getMethod("title", componentClass, componentClass, timesClass);
                    showTitle = Player.class.getMethod("showTitle", titleClass);
                } catch (Throwable ignored) {
                    titleTimes = null;
                    titleCreate = null;
                    showTitle = null;
                }
            }
        } catch (Throwable ignored) {
            miniInstance = null;
            miniDeser = null;
            sendComp = null;
            sendBar = null;
            titleTimes = null;
            titleCreate = null;
            showTitle = null;
        }
        MINI_MESSAGE = miniInstance;
        MINI_DESERIALIZE = miniDeser;
        PLAYER_SEND_COMPONENT = sendComp;
        PLAYER_SEND_ACTIONBAR = sendBar;
        TITLE_TIMES = titleTimes;
        TITLE_CREATE = titleCreate;
        PLAYER_SHOW_TITLE = showTitle;

        Object actionBarType = null;
        Method fromLegacy = null;
        Method spigotSend = null;
        boolean hex = false;
        try {
            Class<?> chatMsgType = Class.forName("net.md_5.bungee.api.ChatMessageType");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object enumVal = Enum.valueOf((Class<Enum>) chatMsgType, "ACTION_BAR");
            Class<?> textCompClass = Class.forName("net.md_5.bungee.api.chat.TextComponent");
            Class<?> baseCompArray = Class.forName("[Lnet.md_5.bungee.api.chat.BaseComponent;");
            fromLegacy = textCompClass.getMethod("fromLegacyText", String.class);
            spigotSend = Player.Spigot.class.getMethod("sendMessage", chatMsgType, baseCompArray);
            actionBarType = enumVal;
        } catch (Throwable ignored) {
            actionBarType = null;
            fromLegacy = null;
            spigotSend = null;
        }
        try {
            Class<?> bungeeColor = Class.forName("net.md_5.bungee.api.ChatColor");
            bungeeColor.getMethod("of", String.class);
            hex = true;
        } catch (Throwable ignored) {
            hex = false;
        }
        SPIGOT_ACTION_BAR_TYPE = actionBarType;
        SPIGOT_FROM_LEGACY = fromLegacy;
        SPIGOT_SEND_MESSAGE = spigotSend;
        SUPPORTS_LEGACY_HEX = hex;
    }

    private final JavaPlugin plugin;

    BukkitBroadcastDispatcher(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    static boolean hasAdventureMiniMessage() {
        return MINI_MESSAGE != null && MINI_DESERIALIZE != null;
    }

    static boolean supportsLegacyHex() {
        return SUPPORTS_LEGACY_HEX;
    }

    /**
     * Deserializes an already-sanitized MiniMessage string (e.g. produced by
     * {@code ShutdownMessageFormatter.formatMiniMessage}) using the visual-only Adventure
     * {@code MiniMessage} instance, or returns {@code null} when Adventure is unavailable.
     */
    static Object deserializeSafeMiniMessage(String safeMiniMessage) {
        if (MINI_MESSAGE == null || MINI_DESERIALIZE == null || safeMiniMessage == null) {
            return null;
        }
        try {
            return MINI_DESERIALIZE.invoke(MINI_MESSAGE, safeMiniMessage);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Dispatch a validated broadcast request. MiniMessage/legacy parsing runs on the calling
     * (control worker) thread BEFORE marshaling lightweight player delivery onto the Bukkit
     * primary thread so untrusted markup never stalls the tick loop.
     */
    ControlBroadcastResponse dispatch(final ControlBroadcastRequest request)
            throws TimeoutException, InterruptedException, Exception {
        final PreparedBroadcast prepared = prepare(request);
        if (Bukkit.isPrimaryThread()) {
            return dispatchPreparedOnMainThread(prepared);
        }
        if (!plugin.isEnabled()) {
            throw new IllegalStateException("plugin disabled");
        }
        return Bukkit.getScheduler()
                .callSyncMethod(plugin, () -> dispatchPreparedOnMainThread(prepared))
                .get(SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    ControlBroadcastResponse dispatchOnMainThread(ControlBroadcastRequest request) {
        return dispatchPreparedOnMainThread(prepare(request));
    }

    static PreparedBroadcast prepare(ControlBroadcastRequest request) {
        ControlBroadcastRequest.Type type = request.resolvedType();
        if (type == null) {
            type = ControlBroadcastRequest.Type.CHAT;
        }
        Set<String> targets = request.normalizedTargets();
        String legacyMessage = BroadcastText.toLegacySection(request.getMessage(), SUPPORTS_LEGACY_HEX);
        String legacySubtitle = type == ControlBroadcastRequest.Type.TITLE
                ? BroadcastText.toLegacySection(request.getSubtitle(), SUPPORTS_LEGACY_HEX)
                : "";
        int fadeInTicks = BroadcastText.msToTicks(request.effectiveFadeInMs());
        int stayTicks = BroadcastText.msToTicks(request.effectiveStayMs());
        int fadeOutTicks = BroadcastText.msToTicks(request.effectiveFadeOutMs());

        Object msgComp = null;
        Object titleObj = null;
        if (MINI_MESSAGE != null && MINI_DESERIALIZE != null) {
            try {
                msgComp = MINI_DESERIALIZE.invoke(
                        MINI_MESSAGE, BroadcastText.toSafeMiniMessage(request.getMessage()));
                if (type == ControlBroadcastRequest.Type.TITLE
                        && TITLE_CREATE != null && TITLE_TIMES != null && PLAYER_SHOW_TITLE != null) {
                    Object subComp = MINI_DESERIALIZE.invoke(
                            MINI_MESSAGE, BroadcastText.toSafeMiniMessage(request.getSubtitle()));
                    Object times = TITLE_TIMES.invoke(
                            null,
                            Duration.ofMillis(request.effectiveFadeInMs()),
                            Duration.ofMillis(request.effectiveStayMs()),
                            Duration.ofMillis(request.effectiveFadeOutMs()));
                    titleObj = TITLE_CREATE.invoke(null, msgComp, subComp, times);
                }
            } catch (Throwable ignored) {
                msgComp = null;
                titleObj = null;
            }
        }
        return new PreparedBroadcast(
                type,
                targets,
                msgComp,
                titleObj,
                legacyMessage,
                legacySubtitle,
                fadeInTicks,
                stayTicks,
                fadeOutTicks);
    }

    private static ControlBroadcastResponse dispatchPreparedOnMainThread(PreparedBroadcast prepared) {
        boolean targeted = !prepared.targets.isEmpty();
        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        int delivered;
        if (prepared.msgComp != null) {
            delivered = dispatchAdventure(prepared, online);
        } else {
            delivered = dispatchLegacy(prepared, online);
        }
        return ControlBroadcastResponse.ok(delivered, prepared.type, targeted);
    }

    /**
     * Reflectively construct a strictly visual-only Adventure {@code MiniMessage} instance
     * (color, decorations, gradient, rainbow, reset, newline — explicitly excluding click, hover,
     * insertion, selector, nbt, score, font, keybind, translatable). Returns {@code null} if
     * unavailable so callers fall back to legacy formatting rather than unrestricted MiniMessage.
     */
    private static Object buildSafeMiniMessage(Class<?> miniClass) {
        try {
            Class<?> tagResolverClass = Class.forName(
                    "net.kyori.adventure.text.minimessage.tag.resolver.TagResolver");
            Class<?> standardTagsClass = Class.forName(
                    "net.kyori.adventure.text.minimessage.tag.standard.StandardTags");
            Object tagBuilder = tagResolverClass.getMethod("builder").invoke(null);
            Method addResolver = tagBuilder.getClass().getMethod("resolver", tagResolverClass);
            String[] safeTagMethods = {
                    "color",
                    "decorations",
                    "gradient",
                    "rainbow",
                    "reset",
                    "newline"
            };
            for (String methodName : safeTagMethods) {
                Object resolver = standardTagsClass.getMethod(methodName).invoke(null);
                addResolver.invoke(tagBuilder, resolver);
            }
            Object safeTags = tagBuilder.getClass().getMethod("build").invoke(tagBuilder);
            Object miniBuilder = miniClass.getMethod("builder").invoke(null);
            miniBuilder.getClass().getMethod("tags", tagResolverClass).invoke(miniBuilder, safeTags);
            return miniBuilder.getClass().getMethod("build").invoke(miniBuilder);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int dispatchAdventure(
            PreparedBroadcast prepared,
            Collection<? extends Player> online
    ) {
        try {
            int delivered = 0;
            for (Player player : online) {
                if (player == null || !player.isOnline()) {
                    continue;
                }
                if (!ControlBroadcastRequest.matchesTarget(prepared.targets, player.getUniqueId(), player.getName())) {
                    continue;
                }
                if (prepared.type == ControlBroadcastRequest.Type.CHAT && PLAYER_SEND_COMPONENT != null) {
                    PLAYER_SEND_COMPONENT.invoke(player, prepared.msgComp);
                    delivered++;
                } else if (prepared.type == ControlBroadcastRequest.Type.ACTIONBAR && PLAYER_SEND_ACTIONBAR != null) {
                    PLAYER_SEND_ACTIONBAR.invoke(player, prepared.msgComp);
                    delivered++;
                } else if (prepared.type == ControlBroadcastRequest.Type.TITLE && prepared.titleObj != null) {
                    PLAYER_SHOW_TITLE.invoke(player, prepared.titleObj);
                    delivered++;
                } else {
                    sendLegacySingle(prepared, player);
                    delivered++;
                }
            }
            return delivered;
        } catch (Throwable ignored) {
            return dispatchLegacy(prepared, online);
        }
    }

    private static int dispatchLegacy(
            PreparedBroadcast prepared,
            Collection<? extends Player> online
    ) {
        int delivered = 0;
        for (Player player : online) {
            if (player == null || !player.isOnline()) {
                continue;
            }
            if (!ControlBroadcastRequest.matchesTarget(prepared.targets, player.getUniqueId(), player.getName())) {
                continue;
            }
            sendLegacySingle(prepared, player);
            delivered++;
        }
        return delivered;
    }

    private static void sendLegacySingle(PreparedBroadcast prepared, Player player) {
        if (prepared.type == ControlBroadcastRequest.Type.CHAT) {
            player.sendMessage(prepared.legacyMessage);
            return;
        }
        if (prepared.type == ControlBroadcastRequest.Type.TITLE) {
            sendLegacyTitle(
                    player,
                    prepared.legacyMessage,
                    prepared.legacySubtitle,
                    prepared.fadeInTicks,
                    prepared.stayTicks,
                    prepared.fadeOutTicks);
            return;
        }
        // ACTIONBAR
        if (SPIGOT_ACTION_BAR_TYPE != null && SPIGOT_FROM_LEGACY != null && SPIGOT_SEND_MESSAGE != null) {
            try {
                Object components = SPIGOT_FROM_LEGACY.invoke(null, prepared.legacyMessage);
                SPIGOT_SEND_MESSAGE.invoke(player.spigot(), SPIGOT_ACTION_BAR_TYPE, components);
                return;
            } catch (Throwable ignored) {
                // fall back to chat
            }
        }
        player.sendMessage(prepared.legacyMessage);
    }

    static final class PreparedBroadcast {
        final ControlBroadcastRequest.Type type;
        final Set<String> targets;
        final Object msgComp;
        final Object titleObj;
        final String legacyMessage;
        final String legacySubtitle;
        final int fadeInTicks;
        final int stayTicks;
        final int fadeOutTicks;

        PreparedBroadcast(
                ControlBroadcastRequest.Type type,
                Set<String> targets,
                Object msgComp,
                Object titleObj,
                String legacyMessage,
                String legacySubtitle,
                int fadeInTicks,
                int stayTicks,
                int fadeOutTicks
        ) {
            this.type = type;
            this.targets = targets;
            this.msgComp = msgComp;
            this.titleObj = titleObj;
            this.legacyMessage = legacyMessage;
            this.legacySubtitle = legacySubtitle;
            this.fadeInTicks = fadeInTicks;
            this.stayTicks = stayTicks;
            this.fadeOutTicks = fadeOutTicks;
        }
    }

    private static void sendLegacyTitle(
            Player player,
            String title,
            String subtitle,
            int fadeInTicks,
            int stayTicks,
            int fadeOutTicks
    ) {
        try {
            if (SEND_TITLE_5 != null) {
                SEND_TITLE_5.invoke(
                        player,
                        title,
                        subtitle,
                        Integer.valueOf(fadeInTicks),
                        Integer.valueOf(stayTicks),
                        Integer.valueOf(fadeOutTicks));
                return;
            }
            if (SEND_TITLE_2 != null) {
                SEND_TITLE_2.invoke(player, title, subtitle);
                return;
            }
        } catch (Throwable ignored) {
            // fallback below
        }
        if (!title.isEmpty()) {
            player.sendMessage(title);
        }
        if (!subtitle.isEmpty()) {
            player.sendMessage(subtitle);
        }
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
