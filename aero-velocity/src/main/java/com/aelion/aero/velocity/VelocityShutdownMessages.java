package com.aelion.aero.velocity;

import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.ShutdownMessageFormatter;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;

/**
 * Renders configured shutdown and lobby-rescue templates on Velocity through the strictly
 * visual-only Adventure MiniMessage resolver.
 */
final class VelocityShutdownMessages {

    private VelocityShutdownMessages() {
    }

    static Component formatProxyShutdown(AeroConfig config) {
        AeroConfig.ShutdownMessagesConfig msgCfg = config == null ? null : config.shutdownMessages();
        if (msgCfg == null || !msgCfg.isProxyShutdownEnabled()) {
            return null;
        }
        String mini = ShutdownMessageFormatter.formatMiniMessage(
                msgCfg.proxyShutdown(), "", "", "", msgCfg.networkName());
        return VelocityBroadcastDispatcher.deserializeSafeMiniMessage(mini);
    }

    static Component formatBackendRescuedChat(
            AeroConfig config,
            String serverName,
            String targetName,
            String reason
    ) {
        AeroConfig.ShutdownMessagesConfig msgCfg = config == null ? null : config.shutdownMessages();
        if (msgCfg == null || !msgCfg.isBackendRescuedChatEnabled()) {
            return null;
        }
        String mini = ShutdownMessageFormatter.formatMiniMessage(
                msgCfg.backendRescuedChat(), serverName, targetName, reason, msgCfg.networkName());
        return VelocityBroadcastDispatcher.deserializeSafeMiniMessage(mini);
    }

    static Component formatBackendNoLobby(
            AeroConfig config,
            String serverName,
            String reason
    ) {
        AeroConfig.ShutdownMessagesConfig msgCfg = config == null ? null : config.shutdownMessages();
        if (msgCfg == null || !msgCfg.isBackendNoLobbyEnabled()) {
            return null;
        }
        String mini = ShutdownMessageFormatter.formatMiniMessage(
                msgCfg.backendNoLobby(), serverName, "", reason, msgCfg.networkName());
        return VelocityBroadcastDispatcher.deserializeSafeMiniMessage(mini);
    }

    static void disconnectAllForShutdown(ProxyServer proxy, AeroConfig config) {
        if (proxy == null) {
            return;
        }
        Component reason = formatProxyShutdown(config);
        if (reason == null) {
            return;
        }
        for (Player player : proxy.getAllPlayers()) {
            if (player != null) {
                player.disconnect(reason);
            }
        }
    }
}
