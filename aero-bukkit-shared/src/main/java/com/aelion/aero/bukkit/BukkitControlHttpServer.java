package com.aelion.aero.bukkit;

import com.aelion.aero.common.ControlApi;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.control.ControlBroadcastResponse;
import com.aelion.aero.common.control.ControlDrainRequest;
import com.aelion.aero.common.control.ControlDrainResponse;
import com.aelion.aero.common.control.ControlHealthResponse;
import com.aelion.aero.common.control.ControlHttpUtil;
import com.aelion.aero.common.control.ControlKickRequest;
import com.aelion.aero.common.control.ControlPlayerActionResponse;
import com.aelion.aero.common.control.ControlPlayerEntry;
import com.aelion.aero.common.control.ControlPlayersResponse;
import com.aelion.aero.common.control.ControlShutdownResponse;
import com.aelion.aero.common.control.ControlTransferRequest;
import com.aelion.aero.common.control.ControlTransferResolver;
import com.aelion.aero.common.fleet.LocalServerState;
import com.aelion.aero.common.json.AeroJson;
import com.aelion.aero.common.readiness.ReadinessSnapshot;
import com.aelion.aero.common.util.Strings;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Loopback-only HTTP control plane for the daemon (backends).
 * Health/status telemetry, graceful drain, graceful shutdown, player list/kick/transfer.
 */
final class BukkitControlHttpServer {

    private static final String SHUTDOWN_KICK = ChatColor.YELLOW + "Server is shutting down.";
    private static final String DEFAULT_KICK = ChatColor.YELLOW + "Kicked by Aelion Aero.";
    private static final long SYNC_TIMEOUT_SECONDS = 5L;
    private static final long AUTH_FAIL_LOG_COOLDOWN_MS = 10_000L;

    private final JavaPlugin plugin;
    private final Logger logger;
    private final AtomicReference<AeroConfig> configRef;
    private final Supplier<BukkitFleetService> fleetSupplier;
    private final BooleanSupplier readySupplier;
    private final AtomicBoolean shutdownRequested = new AtomicBoolean(false);
    private final AtomicLong lastAuthFailLogMs = new AtomicLong(0L);
    private volatile OnlineRoster roster;
    private volatile Supplier<PanelClient> panelClientSupplier;
    private volatile ServerTelemetryCollector telemetryCollector;
    private volatile BukkitDrainManager drainManager;
    private volatile LocalServerState localState;
    private volatile Supplier<ReadinessSnapshot> readinessSupplier;
    private volatile BroadcastHandler broadcastHandler;
    private volatile BukkitShutdownMessageHandler shutdownMessageHandler;
    private volatile String boundAddress = "";
    private volatile int boundPort;
    private HttpServer server;
    private ExecutorService executor;

    @FunctionalInterface
    private interface EndpointHandler {
        void handle(HttpExchange exchange) throws IOException;
    }

    @FunctionalInterface
    interface BroadcastHandler {
        ControlBroadcastResponse dispatch(ControlBroadcastRequest request)
                throws TimeoutException, InterruptedException, Exception;
    }

    BukkitControlHttpServer(
            JavaPlugin plugin,
            AtomicReference<AeroConfig> configRef,
            Supplier<BukkitFleetService> fleetSupplier,
            Supplier<PanelClient> panelClientSupplier,
            OnlineRoster roster,
            ServerTelemetryCollector telemetryCollector,
            BukkitDrainManager drainManager,
            LocalServerState localState,
            BooleanSupplier readySupplier
    ) {
        this(
                plugin,
                plugin.getLogger(),
                configRef,
                fleetSupplier,
                panelClientSupplier,
                roster,
                telemetryCollector,
                drainManager,
                localState,
                readySupplier,
                new BukkitBroadcastDispatcher(plugin)::dispatch);
    }

    BukkitControlHttpServer(
            JavaPlugin plugin,
            Logger logger,
            AtomicReference<AeroConfig> configRef,
            Supplier<BukkitFleetService> fleetSupplier,
            Supplier<PanelClient> panelClientSupplier,
            OnlineRoster roster,
            ServerTelemetryCollector telemetryCollector,
            BukkitDrainManager drainManager,
            LocalServerState localState,
            BooleanSupplier readySupplier,
            BroadcastHandler broadcastHandler
    ) {
        this.plugin = plugin;
        this.logger = logger;
        this.configRef = configRef;
        this.fleetSupplier = fleetSupplier;
        this.panelClientSupplier = panelClientSupplier;
        this.roster = roster;
        this.telemetryCollector = telemetryCollector;
        this.drainManager = drainManager;
        this.localState = localState;
        this.readySupplier = readySupplier == null ? () -> true : readySupplier;
        this.broadcastHandler = broadcastHandler;
    }

    void setBroadcastHandler(BroadcastHandler broadcastHandler) {
        this.broadcastHandler = broadcastHandler;
    }

    void setLocalState(LocalServerState localState) {
        this.localState = localState;
    }

    void setReadinessSupplier(Supplier<ReadinessSnapshot> readinessSupplier) {
        this.readinessSupplier = readinessSupplier;
    }

    void setShutdownMessageHandler(BukkitShutdownMessageHandler shutdownMessageHandler) {
        this.shutdownMessageHandler = shutdownMessageHandler;
    }

    synchronized boolean isListening() {
        return server != null;
    }

    String bindAddress() {
        return boundAddress;
    }

    void setRoster(OnlineRoster roster) {
        this.roster = roster;
    }

    void setPanelClientSupplier(Supplier<PanelClient> panelClientSupplier) {
        this.panelClientSupplier = panelClientSupplier;
    }

    void setTelemetryCollector(ServerTelemetryCollector telemetryCollector) {
        this.telemetryCollector = telemetryCollector;
    }

    void setDrainManager(BukkitDrainManager drainManager) {
        this.drainManager = drainManager;
    }

    synchronized void start(AeroConfig.ControlConfig control) throws IOException {
        if (control == null || !control.enabled()) {
            stop();
            shutdownRequested.set(false);
            return;
        }
        // Validate loopback bind, resolved InetAddress, and token BEFORE stopping an active server.
        InetSocketAddress address = ControlHttpUtil.resolveLoopbackBindAddress(control);
        if (control.token().length() < ControlHttpUtil.MIN_RECOMMENDED_TOKEN_LENGTH) {
            logger.warning("SECURITY WARNING: control.token is shorter than "
                    + ControlHttpUtil.MIN_RECOMMENDED_TOKEN_LENGTH
                    + " characters; use a high-entropy token of at least 32 characters.");
        }

        stop();
        shutdownRequested.set(false);
        ControlHttpUtil.configureServerTimeouts();

        HttpServer created = HttpServer.create(address, 0);
        ExecutorService pool = ControlHttpUtil.newControlExecutor(logger::warning);
        final String expectedToken = control.token();
        final int actualPort = created.getAddress().getPort();

        registerEndpoint(created, ControlApi.HEALTH_PATH, expectedToken, actualPort, exchange -> {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleHealthOrStatus(exchange);
        });

        registerEndpoint(created, ControlApi.STATUS_PATH, expectedToken, actualPort, exchange -> {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleHealthOrStatus(exchange);
        });

        registerEndpoint(created, ControlApi.DRAIN_PATH, expectedToken, actualPort, exchange -> {
            String method = exchange.getRequestMethod();
            if ("GET".equalsIgnoreCase(method)) {
                handleGetDrain(exchange);
                return;
            }
            if ("POST".equalsIgnoreCase(method)) {
                handlePostDrain(exchange);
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
        this.boundPort = actualPort;
        this.boundAddress = control.bind() + ":" + actualPort;
        logger.info("Aero control API listening on " + control.bind() + ":" + actualPort);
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

    synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        this.boundPort = 0;
        this.boundAddress = "";
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private void handleHealthOrStatus(HttpExchange exchange) throws IOException {
        Supplier<ReadinessSnapshot> rs = readinessSupplier;
        ReadinessSnapshot readiness = rs == null ? null : rs.get();
        if (readiness == null) {
            readiness = ReadinessSnapshot.disabled();
        }
        String readinessState = readiness.state().name();
        String readinessReason = Strings.isBlank(readiness.reason()) ? null : readiness.reason();
        boolean readinessBlocking = readiness.state().isBlocking();

        boolean ready = readySupplier.getAsBoolean()
                && roster != null
                && fleetSupplier != null
                && fleetSupplier.get() != null;
        if (!ready || readinessBlocking) {
            ControlHealthResponse resp = ControlHealthResponse.starting()
                    .withReadiness(readinessState, readinessReason);
            if (readinessBlocking) {
                resp.withLocalJoinable(Boolean.FALSE);
            }
            sendJson(exchange, 503, resp);
            return;
        }
        ControlHealthResponse resp = ControlHealthResponse.ok()
                .withReadiness(readinessState, readinessReason);
        BukkitDrainManager drain = drainManager;
        resp.withDraining(drain != null && drain.isDraining());
        LocalServerState state = localState;
        if (state != null) {
            resp.withCustomState(state.customState());
            resp.withLocalJoinable(state.localJoinable());
            resp.withGameGroup(state.gameGroup());
            resp.withMapName(state.mapName());
        }
        OnlineRoster currentRoster = roster;
        if (currentRoster != null) {
            resp.withPlayers(currentRoster.size(), currentRoster.maxPlayers());
        }
        ServerTelemetryCollector collector = telemetryCollector;
        if (collector != null) {
            ServerTelemetryCollector.Snapshot snap = collector.snapshot();
            if (snap != null) {
                resp.withTps(snap.tps1m, snap.tps5m, snap.tps15m, snap.mspt);
                resp.withHeap(snap.heapUsedMb, snap.heapMaxMb);
            }
        }
        sendJson(exchange, 200, resp);
    }

    private void handleGetDrain(HttpExchange exchange) throws IOException {
        BukkitDrainManager drain = drainManager;
        OnlineRoster currentRoster = roster;
        int online = currentRoster == null ? 0 : currentRoster.size();
        if (drain == null) {
            sendJson(exchange, 200, ControlDrainResponse.of(false, online, 0, null, "idle"));
            return;
        }
        sendJson(exchange, 200, drain.status(online));
    }

    private void handlePostDrain(HttpExchange exchange) throws IOException {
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
        final BukkitDrainManager drain = drainManager;
        if (drain == null) {
            sendError(exchange, 503, "drain manager unavailable");
            return;
        }
        if (!plugin.isEnabled()) {
            sendError(exchange, 503, "server shutting down");
            return;
        }
        final ControlDrainRequest drainReq = req;
        try {
            ControlDrainResponse resp = callSyncBounded(() -> drain.handleDrainOnMainThread(drainReq));
            sendJson(exchange, 200, resp);
        } catch (TimeoutException e) {
            sendError(exchange, 504, "main thread timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sendError(exchange, 503, "request interrupted");
        } catch (Exception e) {
            sendError(exchange, 500, "drain failed");
        }
    }

    private void handleListPlayers(HttpExchange exchange) throws IOException {
        OnlineRoster current = roster;
        if (current == null) {
            sendJson(exchange, 200, ControlPlayersResponse.empty());
            return;
        }
        List<ControlPlayerEntry> entries = null;
        if (plugin != null && plugin.isEnabled()) {
            try {
                entries = Bukkit.getScheduler()
                        .callSyncMethod(plugin, current::refreshLiveTelemetryOnMainThread)
                        .get(2L, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable ignored) {
                // Fall back to last cached snapshot if main thread busy or in test harness.
            }
        }
        if (entries == null) {
            entries = current.snapshot();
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
        BroadcastHandler handler = broadcastHandler;
        if (handler == null) {
            sendError(exchange, 503, "broadcast handler unavailable");
            return;
        }
        if (plugin != null && !plugin.isEnabled()) {
            sendError(exchange, 503, "server shutting down");
            return;
        }
        try {
            ControlBroadcastResponse resp = handler.dispatch(req);
            sendJson(exchange, 200, resp);
        } catch (TimeoutException e) {
            sendError(exchange, 504, "main thread timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sendError(exchange, 503, "request interrupted");
        } catch (IllegalStateException e) {
            sendError(exchange, 503, "server shutting down");
        } catch (Exception e) {
            sendError(exchange, 500, "broadcast failed");
        }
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
        final UUID uuid = parseUuid(req == null ? null : req.getUuid());
        if (uuid == null) {
            sendError(exchange, 400, "uuid is required");
            return;
        }
        if (!plugin.isEnabled()) {
            sendError(exchange, 503, "server shutting down");
            return;
        }
        final String rawMessage = req.getMessage();
        final String safeMessage = Strings.isBlank(rawMessage)
                ? DEFAULT_KICK
                : Strings.sanitizeMessage(rawMessage, 512, false);
        boolean ok;
        try {
            Boolean result = callSyncBounded(() -> {
                Player player = Bukkit.getPlayer(uuid);
                if (player != null && player.isOnline()) {
                    player.kickPlayer(Strings.isBlank(safeMessage) ? DEFAULT_KICK : safeMessage);
                    return Boolean.TRUE;
                }
                return Boolean.FALSE;
            });
            ok = Boolean.TRUE.equals(result);
        } catch (TimeoutException e) {
            sendError(exchange, 504, "main thread timed out");
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sendError(exchange, 503, "request interrupted");
            return;
        } catch (Exception e) {
            sendError(exchange, 500, "kick failed");
            return;
        }
        if (!ok) {
            sendError(exchange, 404, "player offline");
            return;
        }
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
        final UUID uuid = parseUuid(req == null ? null : req.getUuid());
        if (uuid == null) {
            sendError(exchange, 400, "uuid is required");
            return;
        }
        final BukkitFleetService fleet = fleetSupplier == null ? null : fleetSupplier.get();
        // Never perform blocking Panel HTTP calls on control worker threads; rely on FleetSnapshotCache.
        final ControlTransferResolver.Result resolved = ControlTransferResolver.resolve(
                req,
                configRef.get(),
                fleet == null ? Collections.emptyList() : fleet.listServers(),
                fleet == null ? Collections.emptyList() : fleet.listGroups(),
                null,
                null);
        if (!resolved.isOk()) {
            sendError(exchange, 400, resolved.error());
            return;
        }
        if (!plugin.isEnabled()) {
            sendError(exchange, 503, "server shutting down");
            return;
        }
        boolean ok;
        try {
            Boolean result = callSyncBounded(() -> {
                if (fleet != null) {
                    return Boolean.valueOf(fleet.connectPlayer(uuid, resolved.proxyServerName()));
                }
                return Boolean.FALSE;
            });
            ok = Boolean.TRUE.equals(result);
        } catch (TimeoutException e) {
            sendError(exchange, 504, "main thread timed out");
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sendError(exchange, 503, "request interrupted");
            return;
        } catch (Exception e) {
            sendError(exchange, 500, "transfer failed");
            return;
        }
        if (!ok) {
            sendError(exchange, 404, "player offline or connect failed");
            return;
        }
        sendJson(exchange, 200, ControlPlayerActionResponse.ok());
    }

    private <T> T callSyncBounded(Callable<T> task) throws Exception {
        if (!plugin.isEnabled()) {
            throw new IllegalStateException("plugin disabled");
        }
        return Bukkit.getScheduler()
                .callSyncMethod(plugin, task)
                .get(SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private void scheduleGracefulShutdown() {
        if (!shutdownRequested.compareAndSet(false, true)) {
            return;
        }
        logger.info("Control API requested graceful shutdown");
        BukkitShutdownMessageHandler handler = shutdownMessageHandler;
        if (handler != null) {
            handler.markShutdownRequested();
        }
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                BukkitDrainManager drain = drainManager;
                boolean draining = drain != null && drain.isDraining();
                for (Player player : Bukkit.getOnlinePlayers()) {
                    if (handler != null) {
                        handler.kickPlayerForShutdown(player, draining, SHUTDOWN_KICK);
                    } else {
                        player.kickPlayer(SHUTDOWN_KICK);
                    }
                }
                Bukkit.getServer().shutdown();
            });
        } catch (RuntimeException e) {
            logger.warning("Failed to schedule graceful shutdown: " + e.getMessage());
        }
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
            logger.warning("Rejected unauthorized loopback control API request (invalid or missing token)");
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
