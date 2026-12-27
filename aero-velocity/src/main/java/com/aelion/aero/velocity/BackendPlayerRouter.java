package com.aelion.aero.velocity;

import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.config.AeroConfig;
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
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.slf4j.Logger;

/**
 * Routes new logins using the live Aero registry, blocks logins while proxy is draining,
 * enforces draining/maintenance gating on mid-session backend switches, and redirects
 * infrastructure backend disconnects/crashes to a healthy Aero lobby.
 */
final class BackendPlayerRouter {

    /** Equivalent to Velocity PostOrder.EARLY; runs before default priority (0) routers. */
    private static final short EARLY_PRIORITY = 16383;
    /** Equivalent to Velocity PostOrder.LATE; runs after custom proxy routers (e.g. LobbyRouter). */
    private static final short LATE_PRIORITY = -16383;
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final BackendRegistryService registryService;
    private final PlayerSessionTracker sessionTracker;
    private final JoinQueueService joinQueueService;
    private final Supplier<AeroConfig> configSupplier;
    private final Logger logger;

    BackendPlayerRouter(
            BackendRegistryService registryService,
            PlayerSessionTracker sessionTracker,
            JoinQueueService joinQueueService,
            Logger logger
    ) {
        this(registryService, sessionTracker, joinQueueService, AeroConfig::empty, logger);
    }

    BackendPlayerRouter(
            BackendRegistryService registryService,
            PlayerSessionTracker sessionTracker,
            JoinQueueService joinQueueService,
            Supplier<AeroConfig> configSupplier,
            Logger logger
    ) {
        this.registryService = registryService;
        this.sessionTracker = sessionTracker;
        this.joinQueueService = joinQueueService;
        this.configSupplier = configSupplier == null ? AeroConfig::empty : configSupplier;
        this.logger = logger;
    }

    private AeroConfig.MessagesConfig messages() {
        AeroConfig cfg = configSupplier.get();
        return cfg == null ? AeroConfig.MessagesConfig.defaults() : cfg.messages();
    }

    static Component renderMessage(
            String template,
            String serverName,
            String targetName,
            String reason,
            String networkName
    ) {
        String safeServer = serverName == null ? "" : serverName;
        String safeTarget = targetName == null ? "" : targetName;
        String safeReason = reason == null ? "" : reason;
        String safeNetwork = networkName == null ? AeroConfig.MessagesConfig.DEFAULT_NETWORK_NAME : networkName;
        TagResolver resolvers = TagResolver.resolver(
                Placeholder.unparsed("server", safeServer),
                Placeholder.unparsed("target", safeTarget),
                Placeholder.unparsed("group", AeroConfig.MessagesConfig.friendlyGroupName(safeServer)),
                Placeholder.unparsed("target_group", AeroConfig.MessagesConfig.friendlyGroupName(safeTarget)),
                Placeholder.unparsed("reason", safeReason),
                Placeholder.unparsed("network", safeNetwork)
        );
        return MINI_MESSAGE.deserialize(template, resolvers);
    }

    @Subscribe(priority = EARLY_PRIORITY)
    public void onLogin(LoginEvent event) {
        if (registryService.isProxyDraining()) {
            AeroConfig.MessagesConfig msg = messages();
            event.setResult(ResultedEvent.ComponentResult.denied(
                    renderMessage(msg.proxyDrain(), "", "", "", msg.networkName())));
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
        if (joinQueueService == null || event.getPlayer() == null) {
            return;
        }
        UUID uuid = event.getPlayer().getUniqueId();
        joinQueueService.releaseInFlightReservation(uuid);
        if (event.getPreviousServer().isPresent()) {
            joinQueueService.removePlayer(uuid, JoinQueueService.RemovalReason.SERVER_SWITCH);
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

    /**
     * Enforce draining / maintenance state on ALL backend connections (including mid-session
     * {@code /server}, lobby signs, and BungeeCord {@code Connect} plugin messages).
     */
    @Subscribe(priority = EARLY_PRIORITY)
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
            AeroConfig.MessagesConfig msg = messages();
            event.getPlayer().sendMessage(
                    renderMessage(msg.backendDrain(), targetName, "", "", msg.networkName()));
        }
        event.setResult(ServerPreConnectEvent.ServerResult.denied());
    }

    @Subscribe(priority = LATE_PRIORITY)
    public void onKickedFromServer(KickedFromServerEvent event) {
        if (registryService.isProxyDraining()) {
            return;
        }
        // Respect custom proxy routers (e.g. RedirectPlayer / Notify / customized DisconnectPlayer).
        KickedFromServerEvent.ServerKickResult currentResult = event.getResult();
        if (currentResult instanceof KickedFromServerEvent.RedirectPlayer
                || currentResult instanceof KickedFromServerEvent.Notify) {
            return;
        }
        if (currentResult instanceof KickedFromServerEvent.DisconnectPlayer) {
            Component resultReason = ((KickedFromServerEvent.DisconnectPlayer) currentResult).getReasonComponent();
            Component serverReason = event.getServerKickReason().orElse(Component.empty());
            if (!resultReason.equals(serverReason) && !resultReason.equals(Component.empty())) {
                return;
            }
        }
        String kickedFromName = event.getServer().getServerInfo().getName();
        String plainReason = event.getServerKickReason()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .orElse("");
        boolean backendDraining = registryService.isBackendDraining(kickedFromName);
        if (!BackendKickFallbackPolicy.shouldFallback(plainReason, backendDraining)) {
            return;
        }
        AeroConfig.MessagesConfig msg = messages();
        Optional<RegisteredServer> fallback = registryService.resolveInitialServer(kickedFromName);
        if (fallback.isPresent()) {
            if (!msg.fallbackRescueEnabled()) {
                return;
            }
            String fallbackName = fallback.get().getServerInfo().getName();
            if (BackendRegistryService.sanitizeName(fallbackName)
                    .equals(BackendRegistryService.sanitizeName(kickedFromName))) {
                return;
            }
            logger.info("Redirecting {} from {} → {} after backend disconnect",
                    event.getPlayer().getUsername(), kickedFromName, fallbackName);
            Component notice = renderMessage(
                    msg.fallbackRescueMessage(), kickedFromName, fallbackName, plainReason, msg.networkName());
            event.setResult(KickedFromServerEvent.RedirectPlayer.create(fallback.get(), notice));
            return;
        }
        if (!msg.noFallbackEnabled()) {
            return;
        }
        Component disconnectScreen = renderMessage(
                msg.noFallbackMessage(), kickedFromName, "", plainReason, msg.networkName());
        event.setResult(KickedFromServerEvent.DisconnectPlayer.create(disconnectScreen));
    }
}
