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

    private final JavaPlugin plugin;
    private final Logger logger;
    private final AtomicReference<AeroConfig> configRef;
    private final Supplier<BukkitFleetService> fleetSupplier;
    private final BooleanSupplier readySupplier;
    private final AtomicBoolean shutdownRequested = new AtomicBoolean(false);
    private volatile OnlineRoster roster;
    private volatile Supplier<PanelClient> panelClientSupplier;
    private volatile ServerTelemetryCollector telemetryCollector;
    private volatile BukkitDrainManager drainManager;
    private volatile LocalServerState localState;
    private volatile BroadcastHandler broadcastHandler;
    private volatile String boundAddress = "";
    private HttpServer server;
    private ExecutorService executor;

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
        stop();
        shutdownRequested.set(false);
        if (!control.enabled()) {
            return;
        }
        if (!control.isLoopbackBind()) {
            throw new IOException("control.bind must be loopback (127.0.0.1 / ::1), got: " + control.bind());
        }
        if (control.token().isEmpty()) {
            throw new IOException("control.token is required when control.enabled=true");
        }

        InetSocketAddress address = new InetSocketAddress(control.bind(), control.port());
        HttpServer created = HttpServer.create(address, 0);
        ExecutorService pool = ControlHttpUtil.newControlExecutor();
        final String expectedToken = control.token();

        created.createContext(ControlApi.HEALTH_PATH, exchange -> {
            if (!authorize(exchange, expectedToken)) {
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleHealthOrStatus(exchange);
        });

        created.createContext(ControlApi.STATUS_PATH, exchange -> {
            if (!authorize(exchange, expectedToken)) {
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleHealthOrStatus(exchange);
        });

        created.createContext(ControlApi.DRAIN_PATH, exchange -> {
            if (!authorize(exchange, expectedToken)) {
                return;
            }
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

        created.createContext(ControlApi.SHUTDOWN_PATH, exchange -> {
            if (!authorize(exchange, expectedToken)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            sendJson(exchange, 202, ControlShutdownResponse.accepted());
            scheduleGracefulShutdown();
        });

        created.createContext(ControlApi.PLAYERS_PATH, exchange -> {
            if (!authorize(exchange, expectedToken)) {
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleListPlayers(exchange);
        });

        created.createContext(ControlApi.PLAYERS_KICK_PATH, exchange -> {
            if (!authorize(exchange, expectedToken)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleKick(exchange);
        });

        created.createContext(ControlApi.PLAYERS_TRANSFER_PATH, exchange -> {
            if (!authorize(exchange, expectedToken)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "method not allowed");
                return;
            }
            handleTransfer(exchange);
        });

        created.createContext(ControlApi.BROADCAST_PATH, exchange -> {
            if (!authorize(exchange, expectedToken)) {
                return;
            }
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
        this.boundAddress = control.bind() + ":" + created.getAddress().getPort();
        logger.info("Aero control API listening on " + control.bind() + ":" + control.port());
    }

    synchronized void stop() {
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

    private void handleHealthOrStatus(HttpExchange exchange) throws IOException {
        boolean ready = readySupplier.getAsBoolean() && roster != null && fleetSupplier != null && fleetSupplier.get() != null;
        if (!ready) {
            sendJson(exchange, 503, ControlHealthResponse.starting());
            return;
        }
        ControlHealthResponse resp = ControlHealthResponse.ok();
        BukkitDrainManager drain = drainManager;
        resp.withDraining(drain != null && drain.isDraining());
        LocalServerState state = localState;
        if (state != null) {
            resp.withCustomState(state.customState());
            resp.withLocalJoinable(state.localJoinable());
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
        final String message = req.getMessage();
        boolean ok;
        try {
            Boolean result = callSyncBounded(() -> {
                Player player = Bukkit.getPlayer(uuid);
                if (player != null && player.isOnline()) {
                    player.kickPlayer(Strings.isBlank(message) ? DEFAULT_KICK : message);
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
        Supplier<PanelClient> clients = panelClientSupplier;
        final ControlTransferResolver.Result resolved = ControlTransferResolver.resolve(
                req,
                configRef.get(),
                fleet == null ? Collections.emptyList() : fleet.listServers(),
                fleet == null ? Collections.emptyList() : fleet.listGroups(),
                null,
                clients == null ? null : clients.get());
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
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                for (Player player : Bukkit.getOnlinePlayers()) {
                    player.kickPlayer(SHUTDOWN_KICK);
                }
                Bukkit.getServer().shutdown();
            });
        } catch (RuntimeException e) {
            logger.warning("Failed to schedule graceful shutdown: " + e.getMessage());
        }
    }

    private static byte[] readBody(HttpExchange exchange) throws IOException {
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

    private boolean authorize(HttpExchange exchange, String expectedToken) throws IOException {
        Headers headers = exchange.getRequestHeaders();
        String provided = headers.getFirst(ControlApi.TOKEN_HEADER);
        if (!ControlHttpUtil.constantTimeEquals(provided, expectedToken)) {
            sendError(exchange, 401, "unauthorized");
            return false;
        }
        return true;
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
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
