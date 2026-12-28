package com.aelion.aero.velocity;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.common.ControlApi;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.BackendEntry;
import com.aelion.aero.common.control.BackendRegistry;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.control.ControlBroadcastResponse;
import com.aelion.aero.common.control.ControlDrainRequest;
import com.aelion.aero.common.control.ControlDrainResponse;
import com.aelion.aero.common.control.ControlFleetNotifyRequest;
import com.aelion.aero.common.control.ControlFleetNotifyResponse;
import com.aelion.aero.common.control.ControlHealthResponse;
import com.aelion.aero.common.control.ControlHttpUtil;
import com.aelion.aero.common.control.ControlKickRequest;
import com.aelion.aero.common.control.ControlPlayerActionResponse;
import com.aelion.aero.common.control.ControlPlayerEntry;
import com.aelion.aero.common.control.ControlPlayersResponse;
import com.aelion.aero.common.control.ControlShutdownResponse;
import com.aelion.aero.common.control.ControlTransferRequest;
import com.aelion.aero.common.control.ControlTransferResolver;
import com.aelion.aero.common.control.JoinQueueService;
import com.aelion.aero.common.control.PlayerSessionTracker;
import com.aelion.aero.common.fleet.FleetNotifyService;
import com.aelion.aero.common.fleet.LocalServerState;
import com.aelion.aero.common.json.AeroJson;
import com.aelion.aero.common.util.Strings;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.slf4j.Logger;

/**
 * Loopback-only HTTP control plane for the daemon.
 */
final class ControlHttpServer {

    private static final int DEFAULT_DRAIN_COUNTDOWN = 10;
    private static final long AUTH_FAIL_LOG_COOLDOWN_MS = 10_000L;
    private static final String DEFAULT_DRAIN_TEMPLATE =
            "Server draining in {seconds}s — transferring you shortly...";

    private final Logger logger;
    private final ProxyServer proxy;
    private final AeroVelocityPlugin plugin;
    private final BackendRegistryService registryService;
    private final AtomicBoolean shutdownRequested = new AtomicBoolean(false);
    private final AtomicLong lastAuthFailLogMs = new AtomicLong(0L);
    private final Object drainLock = new Object();
    private final Map<String, ScheduledTask> activeDrainTasks = new ConcurrentHashMap<>();
    private final AtomicInteger proxyDrainRemaining = new AtomicInteger(0);
    private volatile String boundAddress = "";
    private HttpServer server;
    private ExecutorService executor;

    @FunctionalInterface
    private interface EndpointHandler {
        void handle(HttpExchange exchange) throws IOException;
    }

    ControlHttpServer(
            Logger logger,
            ProxyServer proxy,
            AeroVelocityPlugin plugin,
            BackendRegistryService registryService
    ) {
        this.logger = logger;
        this.proxy = proxy;
        this.plugin = plugin;
        this.registryService = registryService;
    }

    synchronized void start(AeroConfig.ControlConfig control) throws IOException {
        if (control == null || !control.enabled()) {
            stop();
            return;
        }
        InetSocketAddress address = ControlHttpUtil.resolveLoopbackBindAddress(control);
        if (control.token().length() < ControlHttpUtil.MIN_RECOMMENDED_TOKEN_LENGTH) {
            logger.warn("SECURITY WARNING: control.token is shorter than {} characters; "
                    + "use a high-entropy token of at least 32 characters.",
                    ControlHttpUtil.MIN_RECOMMENDED_TOKEN_LENGTH);
        }

        stop();
        ControlHttpUtil.configureServerTimeouts();

        HttpServer created = HttpServer.create(address, 0);
        ExecutorService pool = ControlHttpUtil.newControlExecutor(msg -> logger.warn("{}", msg));
        String expectedToken = control.token();
        int actualPort = created.getAddress().getPort();

        registerEndpoint(created, ControlApi.HEALTH_PATH, expectedToken, actualPort, exchange -> {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            sendJson(exchange, 200, buildStatusResponse());
        });

        registerEndpoint(created, ControlApi.STATUS_PATH, expectedToken, actualPort, exchange -> {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            sendJson(exchange, 200, buildStatusResponse());
        });

        registerEndpoint(created, ControlApi.BACKENDS_PATH, expectedToken, actualPort, exchange -> {
            String method = exchange.getRequestMethod();
            if ("GET".equalsIgnoreCase(method)) {
                sendJson(exchange, 200, registryService.snapshot());
                return;
            }
            if ("PUT".equalsIgnoreCase(method)) {
                try {
                    byte[] bodyBytes = readBody(exchange);
                    BackendRegistry body = AeroJson.mapper().readValue(bodyBytes, BackendRegistry.class);
                    BackendRegistryService.ApplyResult result = registryService.apply(body);
                    sendJson(exchange, 200, result);
                } catch (ControlHttpUtil.PayloadTooLargeException e) {
                    sendError(exchange, 413, "payload too large");
                } catch (Exception e) {
                    logger.warn("Failed to apply backends: {}", Strings.sanitizeForLog(e.getMessage(), 256));
                    sendError(exchange, 400, "invalid backends payload");
                }
                return;
            }
            sendError(exchange, 405, "method not allowed");
        });

        registerEndpoint(created, ControlApi.DRAIN_PATH, expectedToken, actualPort, exchange -> {
            String method = exchange.getRequestMethod();
            if ("GET".equalsIgnoreCase(method)) {
                sendJson(exchange, 200, ControlDrainResponse.of(
                        registryService.isProxyDraining(),
                        proxy.getPlayerCount(),
                        registryService.isProxyDraining() ? proxyDrainRemaining.get() : 0,
                        null,
                        registryService.isProxyDraining() ? "draining" : "idle"));
                return;
            }
            if ("POST".equalsIgnoreCase(method)) {
                handleDrain(exchange);
                return;
            }
            sendError(exchange, 405, "method not allowed");
        });

        registerEndpoint(created, ControlApi.SHUTDOWN_PATH, expectedToken, actualPort, exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            sendJson(exchange, 202, ControlShutdownResponse.accepted());
            scheduleGracefulShutdown();
        });

        registerEndpoint(created, ControlApi.PLAYERS_PATH, expectedToken, actualPort, exchange -> {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleListPlayers(exchange);
        });

        registerEndpoint(created, ControlApi.PLAYERS_KICK_PATH, expectedToken, actualPort, exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleKick(exchange);
        });

        registerEndpoint(created, ControlApi.PLAYERS_TRANSFER_PATH, expectedToken, actualPort, exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleTransfer(exchange);
        });

        registerEndpoint(created, ControlApi.FLEET_NOTIFY_PATH, expectedToken, actualPort, exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleFleetNotify(exchange);
        });

        registerEndpoint(created, ControlApi.BROADCAST_PATH, expectedToken, actualPort, exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleBroadcast(exchange);
        });

        created.setExecutor(pool);
        created.start();
        this.server = created;
        this.executor = pool;
        this.boundAddress = control.bind() + ":" + actualPort;
        logger.info("Aero control API listening on {}:{}", control.bind(), actualPort);
    }

    private void registerEndpoint(
            HttpServer target,
            String exactPath,
            String expectedToken,
            int listeningPort,
            EndpointHandler handler
    ) {
        target.createContext(exactPath, exchange -> {
            try {
                if (ControlHttpUtil.isOverloadRejected()) {
                    sendError(exchange, 503, "service unavailable");
                    return;
                }
                if (!ControlHttpUtil.matchesExactPath(exchange.getRequestURI().getPath(), exactPath)) {
                    sendError(exchange, 404, "not found");
                    return;
                }
                if (!authorize(exchange, expectedToken, listeningPort)) {
                    return;
                }
                handler.handle(exchange);
            } finally {
                exchange.close();
            }
        });
    }

    synchronized boolean isListening() {
        return server != null;
    }

    String bindAddress() {
        return boundAddress;
    }

    int proxyDrainRemainingSeconds() {
        return registryService.isProxyDraining() ? proxyDrainRemaining.get() : 0;
    }

    synchronized void stop() {
        for (ScheduledTask task : activeDrainTasks.values()) {
            task.cancel();
        }
        activeDrainTasks.clear();
        if (server != null) {
            server.stop(0);
            server = null;
        }
        this.boundAddress = "";
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private ControlHealthResponse buildStatusResponse() {
        Runtime rt = Runtime.getRuntime();
        long usedMb = Math.max(0L, (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L));
        long maxMb = Math.max(0L, rt.maxMemory() / (1024L * 1024L));
        ControlHealthResponse resp = ControlHealthResponse.ok()
                .withDraining(registryService.isProxyDraining())
                .withPlayers(proxy.getPlayerCount(), proxy.getConfiguration().getShowMaxPlayers())
                .withHeap(usedMb, maxMb);
        LocalServerState state = plugin.localState();
        if (state != null) {
            resp.withCustomState(state.customState());
            resp.withLocalJoinable(state.localJoinable());
        }
        return resp;
    }

    private void handleDrain(HttpExchange exchange) throws IOException {
        ControlDrainRequest req;
        try {
            byte[] body = readBody(exchange);
            req = body.length == 0
                    ? new ControlDrainRequest()
                    : AeroJson.mapper().readValue(body, ControlDrainRequest.class);
        } catch (ControlHttpUtil.PayloadTooLargeException e) {
            sendError(exchange, 413, "payload too large");
            return;
        } catch (Exception e) {
            sendError(exchange, 400, "invalid drain payload");
            return;
        }

        ControlDrainResponse response = executeDrainRequest(req, Collections.emptySet());
        if (response == null) {
            String serverName = Strings.isBlank(req.getServer())
                    ? ""
                    : BackendRegistryService.sanitizeName(req.getServer());
            sendError(exchange, 404, "backend not registered: " + serverName);
            return;
        }
        sendJson(exchange, 200, response);
    }

    /**
     * Execute a drain/cancel request for a single backend or the whole proxy.
     *
     * @return response, or {@code null} if a specific server was requested and is not registered
     */
    ControlDrainResponse executeDrainRequest(ControlDrainRequest req, Set<String> extraExcludes) {
        synchronized (drainLock) {
            return executeDrainRequestLocked(req, extraExcludes);
        }
    }

    private ControlDrainResponse executeDrainRequestLocked(ControlDrainRequest req, Set<String> extraExcludes) {
        String serverName = Strings.isBlank(req.getServer()) ? null : BackendRegistryService.sanitizeName(req.getServer());
        String key = serverName == null ? "__proxy__" : serverName;
        ScheduledTask existingTask = activeDrainTasks.remove(key);
        if (existingTask != null) {
            existingTask.cancel();
        }

        if (req.isCancel()) {
            if (serverName != null) {
                registryService.setBackendDraining(serverName, false);
                int remaining = proxy.getServer(serverName)
                        .map(s -> s.getPlayersConnected().size())
                        .orElse(0);
                return ControlDrainResponse.of(false, remaining, 0, serverName, "drain cancelled");
            }
            registryService.setProxyDraining(false);
            proxyDrainRemaining.set(0);
            return ControlDrainResponse.of(false, proxy.getPlayerCount(), 0, null, "drain cancelled");
        }

        int countdown = req.countdownSecondsOrDefault(DEFAULT_DRAIN_COUNTDOWN);
        String template = Strings.isBlank(req.getMessage())
                ? DEFAULT_DRAIN_TEMPLATE
                : Strings.sanitizeMessage(req.getMessage().trim(), 512, false);
        String kickMessage = Strings.isBlank(req.getKickMessage())
                ? "Server is restarting."
                : Strings.sanitizeMessage(req.getKickMessage().trim(), 512, false);
        boolean showTitle = req.shouldBroadcastTitle();
        boolean shutdownAfter = req.shouldShutdownAfterDrain();
        Set<String> excludesCopy = extraExcludes == null ? Collections.emptySet() : new HashSet<>(extraExcludes);

        if (serverName != null) {
            Optional<RegisteredServer> targetOpt = proxy.getServer(serverName);
            if (targetOpt.isEmpty()) {
                return null;
            }
            registryService.setBackendDraining(serverName, true);
            int initialCount = targetOpt.get().getPlayersConnected().size();
            if (countdown <= 0 || initialCount == 0) {
                registryService.evacuateServerForDrain(
                        serverName, excludesCopy, req.getTargetServer(), req.getTargetGroup(), kickMessage);
                int after = proxy.getServer(serverName).map(s -> s.getPlayersConnected().size()).orElse(0);
                return ControlDrainResponse.of(true, after, 0, serverName, "evacuated");
            }
            broadcastToPlayers(targetOpt.get().getPlayersConnected(), countdown, template, showTitle);
            AtomicInteger left = new AtomicInteger(countdown);
            ScheduledTask task = proxy.getScheduler().buildTask(plugin, () -> {
                if (!registryService.isBackendDraining(serverName)) {
                    ScheduledTask self = activeDrainTasks.remove(key);
                    if (self != null) {
                        self.cancel();
                    }
                    return;
                }
                Optional<RegisteredServer> srv = proxy.getServer(serverName);
                if (srv.isEmpty() || srv.get().getPlayersConnected().isEmpty()) {
                    ScheduledTask self = activeDrainTasks.remove(key);
                    if (self != null) {
                        self.cancel();
                    }
                    return;
                }
                int rem = left.decrementAndGet();
                if (rem <= 0) {
                    ScheduledTask self = activeDrainTasks.remove(key);
                    if (self != null) {
                        self.cancel();
                    }
                    if (!registryService.isBackendDraining(serverName)) {
                        return;
                    }
                    registryService.evacuateServerForDrain(
                            serverName, excludesCopy, req.getTargetServer(), req.getTargetGroup(), kickMessage);
                    return;
                }
                if (rem <= 5 || rem % 10 == 0) {
                    broadcastToPlayers(srv.get().getPlayersConnected(), rem, template, showTitle);
                }
            }).delay(1L, TimeUnit.SECONDS).repeat(1L, TimeUnit.SECONDS).schedule();
            activeDrainTasks.put(key, task);
            return ControlDrainResponse.of(true, initialCount, countdown, serverName, "drain started");
        }

        // Proxy-wide drain
        registryService.setProxyDraining(true);
        proxyDrainRemaining.set(countdown);
        int initialCount = proxy.getPlayerCount();
        if (countdown <= 0 || initialCount == 0) {
            proxyDrainRemaining.set(0);
            for (Player player : proxy.getAllPlayers()) {
                player.disconnect(Component.text(kickMessage, NamedTextColor.YELLOW));
            }
            if (shutdownAfter) {
                scheduleGracefulShutdown();
            }
            return ControlDrainResponse.of(true, proxy.getPlayerCount(), 0, null, "evacuated");
        }
        broadcastToPlayers(proxy.getAllPlayers(), countdown, template, showTitle);
        ScheduledTask task = proxy.getScheduler().buildTask(plugin, () -> {
            if (!registryService.isProxyDraining()) {
                ScheduledTask self = activeDrainTasks.remove(key);
                if (self != null) {
                    self.cancel();
                }
                return;
            }
            if (proxy.getPlayerCount() == 0) {
                proxyDrainRemaining.set(0);
                ScheduledTask self = activeDrainTasks.remove(key);
                if (self != null) {
                    self.cancel();
                }
                if (shutdownAfter) {
                    scheduleGracefulShutdown();
                }
                return;
            }
            int rem = proxyDrainRemaining.decrementAndGet();
            if (rem <= 0) {
                proxyDrainRemaining.set(0);
                ScheduledTask self = activeDrainTasks.remove(key);
                if (self != null) {
                    self.cancel();
                }
                for (Player player : proxy.getAllPlayers()) {
                    player.disconnect(Component.text(kickMessage, NamedTextColor.YELLOW));
                }
                if (shutdownAfter) {
                    scheduleGracefulShutdown();
                }
                return;
            }
            if (rem <= 5 || rem % 10 == 0) {
                broadcastToPlayers(proxy.getAllPlayers(), rem, template, showTitle);
            }
        }).delay(1L, TimeUnit.SECONDS).repeat(1L, TimeUnit.SECONDS).schedule();
        activeDrainTasks.put(key, task);
        return ControlDrainResponse.of(true, initialCount, countdown, null, "drain started");
    }

    private static void broadcastToPlayers(
            Collection<Player> players,
            int secondsLeft,
            String template,
            boolean showTitle
    ) {
        String text = template.replace("{seconds}", String.valueOf(secondsLeft));
        Component chat = Component.text(text, NamedTextColor.YELLOW);
        Title title = showTitle
                ? Title.title(
                        Component.text("Server Restarting", NamedTextColor.GOLD),
                        Component.text("Transferring in " + secondsLeft + "s", NamedTextColor.YELLOW),
                        Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(1250), Duration.ofMillis(250)))
                : null;
        for (Player player : players) {
            player.sendMessage(chat);
            if (title != null) {
                player.showTitle(title);
            }
        }
    }

    private void handleListPlayers(HttpExchange exchange) throws IOException {
        Collection<Player> allPlayers = proxy.getAllPlayers();
        List<ControlPlayerEntry> entries = new ArrayList<>(allPlayers.size());
        Set<UUID> onlineIds = new HashSet<>(allPlayers.size());
        PlayerSessionTracker sessions = plugin.sessionTracker();
        for (Player player : allPlayers) {
            UUID id = player.getUniqueId();
            onlineIds.add(id);
            long pingMs = player.getPing();
            int protocolVersion = player.getProtocolVersion() != null
                    ? player.getProtocolVersion().getProtocol()
                    : -1;
            long connectedAt = sessions == null ? 0L : sessions.ensureConnected(id);
            entries.add(new ControlPlayerEntry(
                    id.toString(),
                    player.getUsername(),
                    pingMs,
                    protocolVersion,
                    connectedAt));
        }
        if (sessions != null && sessions.size() > onlineIds.size()) {
            sessions.pruneExcept(onlineIds);
        }
        sendJson(exchange, 200, ControlPlayersResponse.of(entries));
    }

    private void handleBroadcast(HttpExchange exchange) throws IOException {
        ControlBroadcastRequest req;
        try {
            byte[] body = readBody(exchange);
            req = AeroJson.mapper().readValue(body, ControlBroadcastRequest.class);
        } catch (ControlHttpUtil.PayloadTooLargeException e) {
            sendError(exchange, 413, "payload too large");
            return;
        } catch (Exception e) {
            sendError(exchange, 400, "invalid broadcast payload");
            return;
        }
        if (req == null) {
            sendError(exchange, 400, "broadcast payload is required");
            return;
        }
        String validationError = req.validate();
        if (validationError != null) {
            sendError(exchange, 400, validationError);
            return;
        }
        VelocityBroadcastDispatcher dispatcher = plugin.broadcastDispatcher();
        if (dispatcher == null) {
            sendError(exchange, 503, "broadcast dispatcher unavailable");
            return;
        }
        ControlBroadcastResponse resp = dispatcher.dispatch(req);
        sendJson(exchange, 200, resp);
    }

    private void handleKick(HttpExchange exchange) throws IOException {
        ControlKickRequest req;
        try {
            byte[] body = readBody(exchange);
            req = AeroJson.mapper().readValue(body, ControlKickRequest.class);
        } catch (ControlHttpUtil.PayloadTooLargeException e) {
            sendError(exchange, 413, "payload too large");
            return;
        } catch (Exception e) {
            sendError(exchange, 400, "invalid kick payload");
            return;
        }
        UUID uuid = parseUuid(req == null ? null : req.getUuid());
        if (uuid == null) {
            sendError(exchange, 400, "uuid is required");
            return;
        }
        Optional<Player> player = proxy.getPlayer(uuid);
        if (!player.isPresent()) {
            sendError(exchange, 404, "player offline");
            return;
        }
        String rawMessage = req.getMessage();
        String safeMessage = Strings.isBlank(rawMessage)
                ? "Kicked by Aelion Aero."
                : Strings.sanitizeMessage(rawMessage, 512, false);
        Component reason = Component.text(Strings.isBlank(safeMessage) ? "Kicked by Aelion Aero." : safeMessage);
        player.get().disconnect(reason);
        sendJson(exchange, 200, ControlPlayerActionResponse.ok());
    }

    private void handleTransfer(HttpExchange exchange) throws IOException {
        ControlTransferRequest req;
        try {
            byte[] body = readBody(exchange);
            req = AeroJson.mapper().readValue(body, ControlTransferRequest.class);
        } catch (ControlHttpUtil.PayloadTooLargeException e) {
            sendError(exchange, 413, "payload too large");
            return;
        } catch (Exception e) {
            sendError(exchange, 400, "invalid transfer payload");
            return;
        }
        UUID uuid = parseUuid(req == null ? null : req.getUuid());
        if (uuid == null) {
            sendError(exchange, 400, "uuid is required");
            return;
        }
        Optional<Player> player = proxy.getPlayer(uuid);
        if (!player.isPresent()) {
            sendError(exchange, 404, "player offline");
            return;
        }
        String groupKey = Strings.isNotBlank(req.getGroupId()) ? req.getGroupId() : req.getGroupName();
        boolean groupOnlyTransfer = Strings.isBlank(req.getProxyServerName())
                && Strings.isBlank(req.getServerId())
                && Strings.isBlank(req.getServerName())
                && Strings.isNotBlank(groupKey);
        VelocityFleetService fleet = plugin.velocityFleetService();
        List<FleetGroupSnapshot> fleetGroups = fleet == null
                ? Collections.emptyList()
                : fleet.cache().listGroups();
        if (groupOnlyTransfer) {
            if (plugin.transfers().connectToGroup(player.get(), groupKey, fleetGroups)) {
                sendJson(exchange, 200, ControlPlayerActionResponse.ok());
                return;
            }
        }
        List<String> registryNames = new ArrayList<>();
        for (BackendEntry entry : registryService.snapshot().getBackends()) {
            if (entry != null && Strings.isNotBlank(entry.getName())) {
                registryNames.add(entry.getName());
            }
        }
        // Never perform blocking Panel HTTP calls on control worker threads; rely on FleetSnapshotCache.
        ControlTransferResolver.Result resolved = ControlTransferResolver.resolve(
                req,
                plugin.aeroConfig(),
                fleet == null ? Collections.emptyList() : fleet.cache().listServers(),
                fleetGroups,
                registryNames,
                null);
        // The panel snapshot does not know about held slots, so a full group goes to the queue.
        boolean groupFull = groupOnlyTransfer && registryService.servesGroup(groupKey, fleetGroups);
        if (resolved.isOk() && !groupFull) {
            Optional<RegisteredServer> target = proxy.getServer(resolved.proxyServerName());
            if (target.isPresent()) {
                plugin.transfers().connect(player.get(), target.get());
                sendJson(exchange, 200, ControlPlayerActionResponse.ok());
                return;
            }
            if (!groupOnlyTransfer) {
                sendError(exchange, 400, "backend not registered: " + resolved.proxyServerName());
                return;
            }
        }
        if (groupOnlyTransfer) {
            JoinQueueService queue = plugin.joinQueueService();
            if (queue != null && queue.isEnabled()) {
                JoinQueueService.EnqueueResult queued = queue.enqueue(uuid, groupKey);
                if (queued.status() == JoinQueueService.EnqueueStatus.TRANSFERRED_IMMEDIATELY) {
                    sendJson(exchange, 200, ControlPlayerActionResponse.ok());
                    return;
                }
                if (queued.isQueued()) {
                    sendJson(exchange, 200, ControlPlayerActionResponse.queued(queued.group(), queued.position()));
                    return;
                }
                if (queued.status() == JoinQueueService.EnqueueStatus.QUEUE_FULL) {
                    sendError(exchange, 429, "join queue full (max " + queued.maxQueueSize() + ")");
                    return;
                }
            }
        }
        if (groupFull) {
            sendError(exchange, 400, "no joinable member for group: " + groupKey);
            return;
        }
        sendError(exchange, 400, resolved.isOk()
                ? "backend not registered: " + resolved.proxyServerName()
                : resolved.error());
    }

    private void handleFleetNotify(HttpExchange exchange) throws IOException {
        ControlFleetNotifyRequest req;
        try {
            byte[] body = readBody(exchange);
            req = AeroJson.mapper().readValue(body, ControlFleetNotifyRequest.class);
        } catch (ControlHttpUtil.PayloadTooLargeException e) {
            sendError(exchange, 413, "payload too large");
            return;
        } catch (Exception e) {
            sendError(exchange, 400, "invalid fleet-notify payload");
            return;
        }
        FleetNotifyService notify = plugin.notifyService();
        int delivered = 0;
        if (notify != null && req != null) {
            delivered = notify.deliverPushed(req.getEvents());
        }
        sendJson(exchange, 200, ControlFleetNotifyResponse.ok(delivered));
    }

    private static byte[] readBody(HttpExchange exchange) throws IOException {
        String contentLength = exchange.getRequestHeaders().getFirst("Content-Length");
        ControlHttpUtil.checkContentLength(contentLength, ControlHttpUtil.MAX_BODY_BYTES);
        try (InputStream in = exchange.getRequestBody()) {
            return ControlHttpUtil.readBodyBounded(in);
        }
    }

    private static UUID parseUuid(String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private void scheduleGracefulShutdown() {
        if (!shutdownRequested.compareAndSet(false, true)) {
            return;
        }
        logger.info("Control API requested graceful shutdown");
        proxy.getScheduler().buildTask(plugin, () -> {
            Component custom = VelocityShutdownMessages.formatProxyShutdown(plugin.aeroConfig());
            Component reason = custom != null ? custom : Component.text("Server is shutting down.");
            for (var player : proxy.getAllPlayers()) {
                player.disconnect(reason);
            }
            proxy.shutdown(custom != null ? custom : Component.text("Aero control shutdown"));
        }).schedule();
    }

    private boolean authorize(HttpExchange exchange, String expectedToken, int listeningPort) throws IOException {
        Headers headers = exchange.getRequestHeaders();
        if (ControlHttpUtil.hasAnyOriginHeader(headers.get("Origin"))) {
            sendError(exchange, 403, "forbidden origin");
            return false;
        }
        if (!ControlHttpUtil.isValidSingleLoopbackHostHeader(headers.get("Host"), listeningPort)) {
            sendError(exchange, 403, "invalid host header");
            return false;
        }
        String provided = headers.getFirst(ControlApi.TOKEN_HEADER);
        if (!ControlHttpUtil.constantTimeEquals(provided, expectedToken)) {
            logAuthFailureRateLimited();
            sendError(exchange, 401, "unauthorized");
            return false;
        }
        return true;
    }

    private void logAuthFailureRateLimited() {
        long now = System.currentTimeMillis();
        long prev = lastAuthFailLogMs.get();
        if (now - prev >= AUTH_FAIL_LOG_COOLDOWN_MS && lastAuthFailLogMs.compareAndSet(prev, now)) {
            logger.warn("Rejected unauthorized loopback control API request (invalid or missing token)");
        }
    }

    private void sendError(HttpExchange exchange, int status, String message) throws IOException {
        send(exchange, status, ControlHttpUtil.errorJson(message));
    }

    private void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        send(exchange, status, AeroJson.mapper().writeValueAsString(body));
    }

    private void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        if (status >= 400) {
            exchange.getResponseHeaders().set("Connection", "close");
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
