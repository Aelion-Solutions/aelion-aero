package com.aelion.aero.bungee;

import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.control.BackendKickFallbackPolicy;
import com.aelion.aero.common.control.JoinQueueService;
import com.aelion.aero.common.control.PlayerSessionTracker;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.event.LoginEvent;
import net.md_5.bungee.api.event.PlayerDisconnectEvent;
import net.md_5.bungee.api.event.PostLoginEvent;
import net.md_5.bungee.api.event.ServerConnectEvent;
import net.md_5.bungee.api.event.ServerKickEvent;
import net.md_5.bungee.api.event.ServerSwitchEvent;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.event.EventHandler;
import net.md_5.bungee.event.EventPriority;

/**
 * Routes proxy joins early using the live Aero registry (aligned with Velocity's EARLY priority
 * so downstream lobby plugins can still override when desired), blocks logins while proxy is
 * draining, enforces draining/maintenance gating on mid-session switches, and redirects
 * infrastructure backend disconnects/crashes to a healthy Aero lobby.
 */
final class BackendPlayerRouter implements Listener {

    private static final String DRAIN_DENY = "This proxy is restarting. Please reconnect shortly.";
    private static final String BACKEND_MAINTENANCE_DENY =
            "§eThat server is currently draining or in maintenance.";
    private static final String FALLBACK_NOTICE =
            "§eYour server went offline. Sent you to a fallback lobby.";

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

    @EventHandler(priority = EventPriority.HIGH)
    public void onLogin(LoginEvent event) {
        if (event.isCancelled()) {
            return;
        }
        if (registryService.isProxyDraining()) {
            event.setCancelled(true);
            event.setCancelReason(TextComponent.fromLegacy(DRAIN_DENY));
        }
    }

    @EventHandler
    public void onPostLogin(PostLoginEvent event) {
        if (sessionTracker != null && event.getPlayer() != null) {
            sessionTracker.onConnect(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onDisconnect(PlayerDisconnectEvent event) {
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

    @EventHandler
    public void onServerSwitch(ServerSwitchEvent event) {
        if (joinQueueService == null || event.getPlayer() == null) {
            return;
        }
        UUID uuid = event.getPlayer().getUniqueId();
        joinQueueService.releaseInFlightReservation(uuid);
        if (event.getFrom() != null) {
            joinQueueService.removePlayer(uuid, JoinQueueService.RemovalReason.SERVER_SWITCH);
        }
    }

    /**
     * Runs at {@link EventPriority#LOW} (early) to mirror Velocity's {@code EARLY} routing order
     * and enforces draining/maintenance gating on BOTH initial and mid-session switches.
     */
    @EventHandler(priority = EventPriority.LOW)
    public void onServerConnect(ServerConnectEvent event) {
        if (event.isCancelled()) {
            return;
        }
        if (event.getReason() == ServerConnectEvent.Reason.JOIN_PROXY) {
            Optional<ServerInfo> target = registryService.resolveInitialServer(null);
            if (target.isPresent()) {
                event.setTarget(target.get());
            } else {
                logger.fine("No Aero try/lobby target for " + event.getPlayer().getName());
            }
        }
        ServerInfo resolvedTarget = event.getTarget();
        if (resolvedTarget == null || !registryService.isBackendDraining(resolvedTarget.getName())) {
            return;
        }
        if (event.getPlayer() != null
                && Permissions.allowsMaintenanceBypass(event.getPlayer()::hasPermission)) {
            return;
        }
        if (event.getReason() == ServerConnectEvent.Reason.JOIN_PROXY) {
            Optional<ServerInfo> fallback = registryService.resolveInitialServer(resolvedTarget.getName());
            if (fallback.isPresent()) {
                event.setTarget(fallback.get());
                return;
            }
        }
        event.setCancelled(true);
        if (event.getPlayer() != null) {
            event.getPlayer().sendMessage(TextComponent.fromLegacy(BACKEND_MAINTENANCE_DENY));
        }
    }

    @EventHandler
    public void onServerKick(ServerKickEvent event) {
        if (event.isCancelled() || registryService.isProxyDraining()) {
            return;
        }
        ServerInfo kickedFrom = event.getKickedFrom();
        String kickedFromName = kickedFrom == null ? null : kickedFrom.getName();
        BaseComponent[] reasonComponents = event.getKickReasonComponent();
        String plainReason = reasonComponents == null ? "" : BaseComponent.toPlainText(reasonComponents);
        boolean backendDraining = kickedFromName != null && registryService.isBackendDraining(kickedFromName);
        if (!BackendKickFallbackPolicy.shouldFallback(plainReason, backendDraining)) {
            return;
        }
        Optional<ServerInfo> fallback = registryService.resolveInitialServer(kickedFromName);
        if (fallback.isEmpty()) {
            return;
        }
        if (kickedFromName != null
                && BackendRegistryService.sanitizeName(fallback.get().getName())
                        .equals(BackendRegistryService.sanitizeName(kickedFromName))) {
            return;
        }
        logger.info("Redirecting " + event.getPlayer().getName() + " from "
                + kickedFromName + " → " + fallback.get().getName() + " after backend disconnect");
        event.setCancelled(true);
        event.setCancelServer(fallback.get());
        event.getPlayer().sendMessage(TextComponent.fromLegacy(FALLBACK_NOTICE));
    }
}
