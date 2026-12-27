package com.aelion.aero.bungee;

import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.ShutdownMessageFormatter;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.connection.ProxiedPlayer;

/**
 * Renders configured shutdown and lobby-rescue templates on BungeeCord/Waterfall proxies using
 * safe placeholder sanitization and legacy hex formatting.
 */
final class BungeeShutdownMessages {

    private BungeeShutdownMessages() {
    }

    static String formatProxyShutdownLegacy(AeroConfig config) {
        AeroConfig.ShutdownMessagesConfig msgCfg = config == null ? null : config.shutdownMessages();
        if (msgCfg == null || !msgCfg.isProxyShutdownEnabled()) {
            return null;
        }
        return ShutdownMessageFormatter.formatLegacy(
                msgCfg.proxyShutdown(), "", "", "", msgCfg.networkName(), true);
    }

    static String formatBackendRescuedChatLegacy(
            AeroConfig config,
            String serverName,
            String targetName,
            String reason
    ) {
        AeroConfig.ShutdownMessagesConfig msgCfg = config == null ? null : config.shutdownMessages();
        if (msgCfg == null || !msgCfg.isBackendRescuedChatEnabled()) {
            return null;
        }
        return ShutdownMessageFormatter.formatLegacy(
                msgCfg.backendRescuedChat(), serverName, targetName, reason, msgCfg.networkName(), true);
    }

    static String formatBackendNoLobbyLegacy(
            AeroConfig config,
            String serverName,
            String reason
    ) {
        AeroConfig.ShutdownMessagesConfig msgCfg = config == null ? null : config.shutdownMessages();
        if (msgCfg == null || !msgCfg.isBackendNoLobbyEnabled()) {
            return null;
        }
        return ShutdownMessageFormatter.formatLegacy(
                msgCfg.backendNoLobby(), serverName, "", reason, msgCfg.networkName(), true);
    }

    static void disconnectAllForShutdown(ProxyServer proxy, AeroConfig config) {
        if (proxy == null) {
            return;
        }
        String legacy = formatProxyShutdownLegacy(config);
        if (legacy == null || legacy.isEmpty()) {
            return;
        }
        BaseComponent component = BungeeBroadcastDispatcher.fromLegacyVisualOnly(legacy);
        for (ProxiedPlayer player : proxy.getPlayers()) {
            if (player != null) {
                player.disconnect(component);
            }
        }
    }
}
