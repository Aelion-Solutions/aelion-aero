package com.aelion.aero.bungee;

import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.BackendKickFallbackPolicy;
import com.aelion.aero.common.control.JoinQueueService;
import com.aelion.aero.common.control.PlayerSessionTracker;
import com.aelion.aero.common.control.ShutdownMessagePolicy;
import com.aelion.aero.common.control.SlotReservations;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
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
public final class BackendPlayerRouter implements Listener {

    private static final String DRAIN_DENY = "This proxy is restarting. Please reconnect shortly.";
    private static final String BACKEND_MAINTENANCE_DENY =
            "§eThat server is currently draining or in maintenance.";

    private final BackendRegistryService registryService;
    private final PlayerSessionTracker sessionTracker;
    private final JoinQueueService joinQueueService;
    private final PlayerTransfers transfers;
    private final Supplier<AeroConfig> configSupplier;
    private final Logger logger;

    BackendPlayerRouter(
            BackendRegistryService registryService,
            PlayerSessionTracker sessionTracker,
            JoinQueueService joinQueueService,
            Logger logger
    ) {
        this(registryService, sessionTracker, joinQueueService, new PlayerTransfers(registryService, new SlotReservations(), () -> joinQueueService), AeroConfig::empty, logger);
    }

    BackendPlayerRouter(
            BackendRegistryService registryService,
            PlayerSessionTracker sessionTracker,
            JoinQueueService joinQueueService,
            PlayerTransfers transfers,
            Supplier<AeroConfig> configSupplier,
            Logger logger
    ) {
        this.registryService = registryService;
        this.sessionTracker = sessionTracker;
        this.joinQueueService = joinQueueService;
        this.transfers = transfers;
        this.configSupplier = configSupplier == null ? AeroConfig::empty : configSupplier;
        this.logger = logger;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLogin(LoginEvent event) {
        if (event.isCancelled()) {
            return;
        }
        if (registryService.isProxyDraining()) {
            event.setCancelled(true);
            String custom = BungeeShutdownMessages.formatProxyShutdownLegacy(currentConfig());
            event.setCancelReason(BungeeBroadcastDispatcher.fromLegacyVisualOnly(
                    custom != null ? custom : DRAIN_DENY));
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
        transfers.onDisconnected(uuid);
        if (joinQueueService != null) {
            joinQueueService.removePlayer(uuid, JoinQueueService.RemovalReason.DISCONNECT);
        }
    }

    @EventHandler
    public void onServerSwitch(ServerSwitchEvent event) {
        if (event.getPlayer() == null) {
            return;
        }
        UUID uuid = event.getPlayer().getUniqueId();
        if (event.getPlayer().getServer() != null) {
            transfers.onArrived(uuid, event.getPlayer().getServer().getInfo().getName());
        }
        if (joinQueueService == null) {
            return;
        }
        if (event.getFrom() != null) {
            joinQueueService.removePlayer(uuid, JoinQueueService.RemovalReason.SERVER_SWITCH);
        }
    }

    /**
     * Runs at {@link EventPriority#LOW} (early) to mirror Velocity's {@code EARLY} routing order
     * for initial server selection, and checks draining immediately for early rejection.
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
        enforceBackendDrain(event);
    }

    /**
     * Final enforcement gate at {@link EventPriority#HIGHEST} so {@code NORMAL}/{@code HIGH}
     * routing, party, or forced-host plugins cannot redirect non-bypass players onto a draining
     * or maintenance backend (or un-cancel an earlier drain rejection).
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onServerConnectEnforceDrain(ServerConnectEvent event) {
        if (event.isCancelled()) {
            return;
        }
        enforceBackendDrain(event);
    }

    private void enforceBackendDrain(ServerConnectEvent event) {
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
            event.getPlayer().sendMessage(BungeeBroadcastDispatcher.fromLegacyVisualOnly(BACKEND_MAINTENANCE_DENY));
        }
    }

    @EventHandler
    public void onServerKick(ServerKickEvent event) {
        if (event.getKickedFrom() != null) {
            transfers.onKicked(event.getPlayer().getUniqueId(), event.getKickedFrom().getName());
        }
        if (event.isCancelled() || registryService.isProxyDraining()) {
            return;
        }
        ServerInfo kickedFrom = event.getKickedFrom();
        String kickedFromName = kickedFrom == null ? "" : kickedFrom.getName();
        BaseComponent[] reasonComponents = event.getKickReasonComponent();
        String plainReason = reasonComponents == null ? "" : BaseComponent.toPlainText(reasonComponents);
        boolean backendDraining = !kickedFromName.isEmpty() && registryService.isBackendDraining(kickedFromName);
        if (!BackendKickFallbackPolicy.shouldFallback(plainReason, backendDraining)) {
            return;
        }
        AeroConfig cfg = currentConfig();
        AeroConfig.ShutdownMessagesConfig msgCfg = cfg.shutdownMessages();

        Optional<ServerInfo> fallback = registryService.resolveInitialServer(
                kickedFromName.isEmpty() ? null : kickedFromName);
        if (fallback.isPresent()) {
            String fallbackName = fallback.get().getName();
            if (kickedFromName.isEmpty()
                    || !BackendRegistryService.sanitizeName(fallbackName)
                            .equals(BackendRegistryService.sanitizeName(kickedFromName))) {
                logger.info("Redirecting " + event.getPlayer().getName() + " from "
                        + kickedFromName + " → " + fallbackName + " after backend disconnect");
                event.setCancelled(true);
                event.setCancelServer(fallback.get());
                String rescued = BungeeShutdownMessages.formatBackendRescuedChatLegacy(
                        cfg, kickedFromName, fallbackName, plainReason);
                if (rescued != null && !rescued.isEmpty()) {
                    event.getPlayer().sendMessage(BungeeBroadcastDispatcher.fromLegacyVisualOnly(rescued));
                }
                return;
            }
        }

        // No healthy fallback lobby available: replace vanilla shutdown reason with configured
        // backend-no-lobby screen, strictly preserving custom server kicks/reasons.
        if (ShutdownMessagePolicy.shouldReplaceReason(plainReason, msgCfg)) {
            String noLobby = BungeeShutdownMessages.formatBackendNoLobbyLegacy(cfg, kickedFromName, plainReason);
            if (noLobby != null && !noLobby.isEmpty()) {
                event.setReason(BungeeBroadcastDispatcher.fromLegacyVisualOnly(noLobby));
            }
        }
    }

    private AeroConfig currentConfig() {
        AeroConfig cfg = configSupplier.get();
        return cfg == null ? AeroConfig.empty() : cfg;
    }
}
