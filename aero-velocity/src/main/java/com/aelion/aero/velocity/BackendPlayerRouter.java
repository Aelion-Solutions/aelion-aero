package com.aelion.aero.velocity;

import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.BackendKickFallbackPolicy;
import com.aelion.aero.common.control.JoinQueueService;
import com.aelion.aero.common.control.PlayerSessionTracker;
import com.aelion.aero.common.control.ShutdownMessagePolicy;
import com.aelion.aero.common.control.SlotReservations;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.slf4j.Logger;

/**
 * Routes new logins using the live Aero registry, blocks logins while proxy is draining,
 * enforces draining/maintenance gating on mid-session backend switches, and redirects
 * infrastructure backend disconnects/crashes to a healthy Aero lobby.
 */
final class BackendPlayerRouter {

    /** Equivalent to Velocity PostOrder.EARLY; runs before default priority (0) routers. */
    static final short EARLY_PRIORITY = 16383;
    /** Equivalent to Velocity PostOrder.LAST; runs after NORMAL/LATE routing plugins to enforce drain gates. */
    static final short LAST_PRIORITY = -32768;
    private static final Component DRAIN_DENY = Component.text(
            "This proxy is restarting. Please reconnect shortly.",
            NamedTextColor.YELLOW
    );
    private static final Component BACKEND_MAINTENANCE_DENY = Component.text(
            "That server is currently draining or in maintenance.",
            NamedTextColor.YELLOW
    );

    private final BackendRegistryService registryService;
    private final PlayerSessionTracker sessionTracker;
    private final JoinQueueService joinQueueService;
    private final SlotReservations reservations;
    private final Supplier<AeroConfig> configSupplier;
    private final Logger logger;

    BackendPlayerRouter(
            BackendRegistryService registryService,
            PlayerSessionTracker sessionTracker,
            JoinQueueService joinQueueService,
            Logger logger
    ) {
        this(registryService, sessionTracker, joinQueueService, new SlotReservations(), AeroConfig::empty, logger);
    }

    BackendPlayerRouter(
            BackendRegistryService registryService,
            PlayerSessionTracker sessionTracker,
            JoinQueueService joinQueueService,
            SlotReservations reservations,
            Supplier<AeroConfig> configSupplier,
            Logger logger
    ) {
        this.registryService = registryService;
        this.sessionTracker = sessionTracker;
        this.joinQueueService = joinQueueService;
        this.reservations = reservations;
        this.configSupplier = configSupplier == null ? AeroConfig::empty : configSupplier;
        this.logger = logger;
    }

    @Subscribe(priority = LAST_PRIORITY)
    public void onLogin(LoginEvent event) {
        if (registryService.isProxyDraining()) {
            Component custom = VelocityShutdownMessages.formatProxyShutdown(currentConfig());
            event.setResult(ResultedEvent.ComponentResult.denied(custom != null ? custom : DRAIN_DENY));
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
        reservations.disconnected(uuid);
        if (joinQueueService != null) {
            joinQueueService.removePlayer(uuid, JoinQueueService.RemovalReason.DISCONNECT);
        }
    }

    @Subscribe
    public void onServerConnected(ServerConnectedEvent event) {
        if (joinQueueService == null || event.getPlayer() == null) {
            return;
        }
        UUID uuid = event.getPlayer().getUniqueId();
        if (event.getPreviousServer().isPresent()) {
            joinQueueService.removePlayer(uuid, JoinQueueService.RemovalReason.SERVER_SWITCH);
        }
    }

    /**
     * Frees the held slot only once the backend lists the player, so the slot is never uncounted
     * between the two.
     */
    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        event.getPlayer().getCurrentServer().ifPresent(current ->
                reservations.arrived(event.getPlayer().getUniqueId(), current.getServerInfo().getName()));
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

    /**
     * Enforce draining / maintenance state at {@link #LAST_PRIORITY} ({@code PostOrder.LAST}) on
     * ALL backend connections so {@code NORMAL}/{@code LATE} routing, party, or forced-host
     * plugins cannot override drain enforcement for non-bypass players.
     */
    @Subscribe(priority = LAST_PRIORITY)
    public void onServerPreConnect(ServerPreConnectEvent event) {
        if (event.getPlayer() == null || !event.getResult().isAllowed()) {
            return;
        }
        Optional<RegisteredServer> targetOpt = event.getResult().getServer();
        if (targetOpt.isEmpty()) {
            return;
        }
        String targetName = targetOpt.get().getServerInfo().getName();
        if (!registryService.isBackendDraining(targetName)) {
            return;
        }
        if (Permissions.allowsMaintenanceBypass(event.getPlayer()::hasPermission)) {
            return;
        }
        if (event.getPreviousServer() == null) {
            Optional<RegisteredServer> fallback = registryService.resolveInitialServer(targetName);
            if (fallback.isPresent()) {
                event.setResult(ServerPreConnectEvent.ServerResult.allowed(fallback.get()));
                return;
            }
        } else {
            event.getPlayer().sendMessage(BACKEND_MAINTENANCE_DENY);
        }
        event.setResult(ServerPreConnectEvent.ServerResult.denied());
    }

    @Subscribe
    public void onKickedFromServer(KickedFromServerEvent event) {
        if (registryService.isProxyDraining()) {
            return;
        }
        String kickedFromName = event.getServer().getServerInfo().getName();
        String plainReason = event.getServerKickReason()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .orElse("");
        boolean backendDraining = registryService.isBackendDraining(kickedFromName);
        if (!BackendKickFallbackPolicy.shouldFallback(plainReason, backendDraining)) {
            return;
        }
        AeroConfig cfg = currentConfig();
        AeroConfig.ShutdownMessagesConfig msgCfg = cfg.shutdownMessages();

        Optional<RegisteredServer> fallback = registryService.resolveInitialServer(kickedFromName);
        if (fallback.isPresent()) {
            String fallbackName = fallback.get().getServerInfo().getName();
            if (!BackendRegistryService.sanitizeName(fallbackName)
                    .equals(BackendRegistryService.sanitizeName(kickedFromName))) {
                logger.info("Redirecting {} from {} → {} after backend disconnect",
                        event.getPlayer().getUsername(), kickedFromName, fallbackName);
                Component rescued = VelocityShutdownMessages.formatBackendRescuedChat(
                        cfg, kickedFromName, fallbackName, plainReason);
                if (rescued != null) {
                    event.setResult(KickedFromServerEvent.RedirectPlayer.create(fallback.get(), rescued));
                } else {
                    event.setResult(KickedFromServerEvent.RedirectPlayer.create(fallback.get()));
                }
                return;
            }
        }

        // No healthy fallback lobby available: replace vanilla shutdown reason with configured
        // backend-no-lobby screen, strictly preserving custom server kicks/reasons.
        if (ShutdownMessagePolicy.shouldReplaceReason(plainReason, msgCfg)) {
            Component noLobby = VelocityShutdownMessages.formatBackendNoLobby(cfg, kickedFromName, plainReason);
            if (noLobby != null) {
                event.setResult(KickedFromServerEvent.DisconnectPlayer.create(noLobby));
            }
        }
    }

    private AeroConfig currentConfig() {
        AeroConfig cfg = configSupplier.get();
        return cfg == null ? AeroConfig.empty() : cfg;
    }
}
