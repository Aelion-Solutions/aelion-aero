package com.aelion.aero.velocity;

import com.aelion.aero.common.control.BackendKickFallbackPolicy;
import com.aelion.aero.common.control.JoinQueueService;
import com.aelion.aero.common.control.PlayerSessionTracker;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.slf4j.Logger;

/**
 * Routes new logins using the live Aero registry, blocks logins while proxy is draining, and
 * redirects non-moderation backend disconnects/crashes to a healthy Aero lobby.
 */
final class BackendPlayerRouter {

    /** Equivalent to Velocity PostOrder.EARLY; runs before default priority (0) routers. */
    private static final short EARLY_PRIORITY = 16383;
    private static final Component DRAIN_DENY = Component.text(
            "This proxy is restarting. Please reconnect shortly.",
            NamedTextColor.YELLOW
    );
    private static final Component FALLBACK_NOTICE = Component.text(
            "Your server went offline. Sent you to a fallback lobby.",
            NamedTextColor.YELLOW
    );

    private final BackendRegistryService registryService;
    private final PlayerSessionTracker sessionTracker;
    private final JoinQueueService joinQueueService;
    private final Logger logger;

    BackendPlayerRouter(
            BackendRegistryService registryService,
            PlayerSessionTracker sessionTracker,
            JoinQueueService joinQueueService,
            Logger logger
    ) {
        this.registryService = registryService;
        this.sessionTracker = sessionTracker;
        this.joinQueueService = joinQueueService;
        this.logger = logger;
    }

    @Subscribe(priority = EARLY_PRIORITY)
    public void onLogin(LoginEvent event) {
        if (registryService.isProxyDraining()) {
            event.setResult(ResultedEvent.ComponentResult.denied(DRAIN_DENY));
        }
    }

    @Subscribe
    public void onPostLogin(PostLoginEvent event) {
        if (sessionTracker != null && event.getPlayer() != null) {
            sessionTracker.onConnect(event.getPlayer().getUniqueId());
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        if (event.getPlayer() == null) {
            return;
        }
        UUID uuid = event.getPlayer().getUniqueId();
        if (sessionTracker != null) {
            sessionTracker.onDisconnect(uuid);
        }
        if (joinQueueService != null) {
            joinQueueService.removePlayer(uuid, JoinQueueService.RemovalReason.DISCONNECT);
        }
    }

    @Subscribe
    public void onServerConnected(ServerConnectedEvent event) {
        if (joinQueueService != null
                && event.getPlayer() != null
                && event.getPreviousServer().isPresent()) {
            joinQueueService.removePlayer(
                    event.getPlayer().getUniqueId(),
                    JoinQueueService.RemovalReason.SERVER_SWITCH);
        }
    }

    @Subscribe(priority = EARLY_PRIORITY)
    public void onChooseInitialServer(PlayerChooseInitialServerEvent event) {
        Optional<RegisteredServer> target = registryService.resolveInitialServer(null);
        if (target.isEmpty()) {
            logger.debug("No Aero try/lobby target for {}; leaving Velocity default",
                    event.getPlayer().getUsername());
            return;
        }
        event.setInitialServer(target.get());
    }

    @Subscribe
    public void onKickedFromServer(KickedFromServerEvent event) {
        if (registryService.isProxyDraining()) {
            return;
        }
        String plainReason = event.getServerKickReason()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .orElse("");
        if (!BackendKickFallbackPolicy.shouldFallback(plainReason)) {
            return;
        }
        String kickedFromName = event.getServer().getServerInfo().getName();
        Optional<RegisteredServer> fallback = registryService.resolveInitialServer(kickedFromName);
        if (fallback.isEmpty()) {
            return;
        }
        String fallbackName = fallback.get().getServerInfo().getName();
        if (BackendRegistryService.sanitizeName(fallbackName)
                .equals(BackendRegistryService.sanitizeName(kickedFromName))) {
            return;
        }
        logger.info("Redirecting {} from {} → {} after backend disconnect",
                event.getPlayer().getUsername(), kickedFromName, fallbackName);
        event.setResult(KickedFromServerEvent.RedirectPlayer.create(fallback.get(), FALLBACK_NOTICE));
    }
}
