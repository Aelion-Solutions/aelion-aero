package com.aelion.aero.bukkit;

import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.api.PanelApiException;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.api.PanelNotConfiguredException;
import com.aelion.aero.common.api.SelfStatusRequest;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.fleet.LocalServerState;
import com.aelion.aero.common.module.ModuleReport;
import com.aelion.aero.common.readiness.ReadinessSnapshot;
import com.aelion.aero.common.util.Strings;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Periodically pushes live MOTD, player counts, TPS/MSPT telemetry, drain state, and
 * plugin-reported {@code customState} / {@code localJoinable} to
 * {@code POST /api/aero/v1/self/status}.
 *
 * <p>Plugin state changes trigger a coalesced/debounced early push ({@value #DEFAULT_DEBOUNCE_MS}ms)
 * so the panel and lobby signs reflect transitions like {@code INGAME} / unjoinable within
 * milliseconds without waiting for the next 3s tick or firing duplicate requests for back-to-back
 * setters.
 *
 * <p>Runs on {@link AeroIo}, not the Bukkit primary thread.
 */
public final class SelfStatusReporter {

    static final long DEFAULT_DEBOUNCE_MS = 50L;
    static final int DEBOUNCE_BURST_CAPACITY = 3;
    static final long SUSTAINED_MIN_INTERVAL_MS = 500L;
    private static final long PERIOD_MS = 3_000L;
    private static final long HEARTBEAT_INTERVAL_MS = 30_000L;
    private static final long MAX_BACKOFF_MS = 30_000L;
    private static final double TPS_SIGNIFICANT_DELTA = 1.0;

    private final AtomicReference<AeroConfig> configRef;
    private final Supplier<String> motdSupplier;
    private final IntSupplier onlinePlayersSupplier;
    private final IntSupplier maxPlayersSupplier;
    private final Supplier<ServerTelemetryCollector.Snapshot> telemetrySupplier;
    private final BooleanSupplier drainingSupplier;
    private final LocalServerState localState;
    private final Supplier<ReadinessSnapshot> readinessSupplier;
    private final Function<AeroConfig, PanelClient> clientFactory;
    private final AeroIo aeroIo;
    private final Logger logger;
    private final long debounceMs;
    private final Object rateLimitLock = new Object();
    private int burstTokens = DEBOUNCE_BURST_CAPACITY;
    private long lastTokenRefillMs = System.currentTimeMillis();

    private final AtomicBoolean pushInFlight = new AtomicBoolean(false);
    private final AtomicBoolean debouncedScheduled = new AtomicBoolean(false);
    private final AtomicBoolean dirtyDuringPush = new AtomicBoolean(false);
    private final AtomicReference<ScheduledFuture<?>> taskRef = new AtomicReference<ScheduledFuture<?>>();
    private final AtomicReference<ScheduledFuture<?>> debounceTaskRef = new AtomicReference<ScheduledFuture<?>>();

    private volatile Supplier<ModuleReport> moduleReport = ModuleReport::off;

    private volatile String lastMotdSent;
    private volatile int lastPlayersSent = Integer.MIN_VALUE;
    private volatile int lastMaxSent = Integer.MIN_VALUE;
    private volatile Boolean lastDrainingSent;
    private volatile Boolean lastLocalJoinableSent;
    private volatile String lastCustomStateSent;
    private volatile String lastGameGroupSent;
    private volatile String lastMapNameSent;
    private volatile String lastReadinessStateSent;
    private volatile String lastReadinessReasonSent;
    private volatile double lastTps1mSent = Double.NaN;
    private volatile long lastPushAtMs;
    private volatile int consecutiveFailures;
    private volatile long nextAllowedAttemptAtMs;

    SelfStatusReporter(
            AtomicReference<AeroConfig> configRef,
            final MotdTracker motdTracker,
            final OnlineRoster roster,
            final ServerTelemetryCollector telemetryCollector,
            final BukkitDrainManager drainManager,
            LocalServerState localState,
            final Supplier<PanelHttp> panelHttp,
            AeroIo aeroIo,
            Logger logger
    ) {
        this(
                configRef,
                motdTracker,
                roster,
                telemetryCollector,
                drainManager,
                localState,
                null,
                panelHttp,
                aeroIo,
                logger);
    }

    SelfStatusReporter(
            AtomicReference<AeroConfig> configRef,
            final MotdTracker motdTracker,
            final OnlineRoster roster,
            final ServerTelemetryCollector telemetryCollector,
            final BukkitDrainManager drainManager,
            LocalServerState localState,
            final Supplier<ReadinessSnapshot> readinessSupplier,
            final Supplier<PanelHttp> panelHttp,
            AeroIo aeroIo,
            Logger logger
    ) {
        this(
                configRef,
                () -> motdTracker == null ? "" : motdTracker.motd(),
                () -> roster == null ? 0 : roster.size(),
                () -> roster == null ? 0 : roster.maxPlayers(),
                () -> telemetryCollector == null ? null : telemetryCollector.snapshot(),
                () -> drainManager != null && drainManager.isDraining(),
                localState,
                readinessSupplier,
                cfg -> {
                    PanelHttp http = panelHttp == null ? null : panelHttp.get();
                    return http == null ? null : http.panelClient(cfg);
                },
                aeroIo,
                logger,
                DEFAULT_DEBOUNCE_MS
        );
    }

    SelfStatusReporter(
            AtomicReference<AeroConfig> configRef,
            Supplier<String> motdSupplier,
            IntSupplier onlinePlayersSupplier,
            IntSupplier maxPlayersSupplier,
            Supplier<ServerTelemetryCollector.Snapshot> telemetrySupplier,
            BooleanSupplier drainingSupplier,
            LocalServerState localState,
            Function<AeroConfig, PanelClient> clientFactory,
            AeroIo aeroIo,
            Logger logger,
            long debounceMs
    ) {
        this(
                configRef,
                motdSupplier,
                onlinePlayersSupplier,
                maxPlayersSupplier,
                telemetrySupplier,
                drainingSupplier,
                localState,
                null,
                clientFactory,
                aeroIo,
                logger,
                debounceMs);
    }

    SelfStatusReporter(
            AtomicReference<AeroConfig> configRef,
            Supplier<String> motdSupplier,
            IntSupplier onlinePlayersSupplier,
            IntSupplier maxPlayersSupplier,
            Supplier<ServerTelemetryCollector.Snapshot> telemetrySupplier,
            BooleanSupplier drainingSupplier,
            LocalServerState localState,
            Supplier<ReadinessSnapshot> readinessSupplier,
            Function<AeroConfig, PanelClient> clientFactory,
            AeroIo aeroIo,
            Logger logger,
            long debounceMs
    ) {
        this.configRef = configRef;
        this.motdSupplier = motdSupplier;
        this.onlinePlayersSupplier = onlinePlayersSupplier;
        this.maxPlayersSupplier = maxPlayersSupplier;
        this.telemetrySupplier = telemetrySupplier;
        this.drainingSupplier = drainingSupplier;
        this.localState = localState == null ? new LocalServerState() : localState;
        this.readinessSupplier = readinessSupplier;
        this.clientFactory = clientFactory;
        this.aeroIo = aeroIo;
        this.logger = logger == null ? Logger.getLogger(SelfStatusReporter.class.getName()) : logger;
        this.debounceMs = Math.max(1L, debounceMs);
    }

    /** Where to get the state of the modules. It is part of every push while modules are in use. */
    void setModuleReport(Supplier<ModuleReport> moduleReport) {
        this.moduleReport = moduleReport;
    }

    public synchronized void start() {
        stop();
        if (aeroIo == null) {
            return;
        }
        ScheduledFuture<?> future = aeroIo.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                schedulePush(false, false);
            }
        }, PERIOD_MS, PERIOD_MS, TimeUnit.MILLISECONDS);
        taskRef.set(future);
    }

    public synchronized void stop() {
        ScheduledFuture<?> existing = taskRef.getAndSet(null);
        if (existing != null) {
            existing.cancel(false);
        }
        ScheduledFuture<?> pendingDebounce = debounceTaskRef.getAndSet(null);
        if (pendingDebounce != null) {
            pendingDebounce.cancel(false);
        }
        debouncedScheduled.set(false);
        dirtyDuringPush.set(false);
    }

    /**
     * Trigger an immediate asynchronous status push (e.g., when drain state changes).
     * Drain transitions are allowed to bypass failure backoff.
     */
    void triggerNow() {
        if (aeroIo == null) {
            return;
        }
        try {
            aeroIo.executor().execute(new Runnable() {
                @Override
                public void run() {
                    schedulePush(true, true);
                }
            });
        } catch (RuntimeException ignored) {
            // executor shut down
        }
    }

    /**
     * Trigger a coalesced/debounced early status push (e.g., when a plugin updates
     * {@code localState} or {@code localJoinable}). Multiple rapid calls coalesce into a single
     * HTTP POST within {@link #debounceMs} milliseconds for short bursts (up to
     * {@value #DEBOUNCE_BURST_CAPACITY} transitions), then throttle sustained updates to at most
     * one push per {@value #SUSTAINED_MIN_INTERVAL_MS}ms while still honoring exponential backoff
     * during Panel outages.
     */
    void triggerDebounced() {
        if (aeroIo == null) {
            return;
        }
        if (pushInFlight.get()) {
            dirtyDuringPush.set(true);
        }
        if (!debouncedScheduled.compareAndSet(false, true)) {
            return;
        }
        long delayMs = computeDebouncedDelayMs();
        try {
            ScheduledFuture<?> future = aeroIo.executor().schedule(new Runnable() {
                @Override
                public void run() {
                    debouncedScheduled.set(false);
                    schedulePush(true, false);
                }
            }, delayMs, TimeUnit.MILLISECONDS);
            debounceTaskRef.set(future);
        } catch (RuntimeException ignored) {
            debouncedScheduled.set(false);
        }
    }

    private long computeDebouncedDelayMs() {
        long now = System.currentTimeMillis();
        synchronized (rateLimitLock) {
            long elapsed = Math.max(0L, now - lastTokenRefillMs);
            if (elapsed >= SUSTAINED_MIN_INTERVAL_MS) {
                long refilled = elapsed / SUSTAINED_MIN_INTERVAL_MS;
                burstTokens = (int) Math.min(DEBOUNCE_BURST_CAPACITY, burstTokens + refilled);
                lastTokenRefillMs = (burstTokens >= DEBOUNCE_BURST_CAPACITY)
                        ? now
                        : lastTokenRefillMs + (refilled * SUSTAINED_MIN_INTERVAL_MS);
            }
            if (burstTokens > 0) {
                burstTokens--;
                if (burstTokens == DEBOUNCE_BURST_CAPACITY - 1) {
                    lastTokenRefillMs = now;
                }
                return debounceMs;
            }
            long waitUntilRefill = Math.max(0L, (lastTokenRefillMs + SUSTAINED_MIN_INTERVAL_MS) - now);
            lastTokenRefillMs += SUSTAINED_MIN_INTERVAL_MS;
            return Math.max(debounceMs, waitUntilRefill);
        }
    }

    private void schedulePush(boolean force, boolean bypassBackoff) {
        long nowMs = System.currentTimeMillis();
        if (!bypassBackoff && nowMs < nextAllowedAttemptAtMs) {
            return;
        }
        AeroConfig config = configRef.get();
        if (config == null || !config.isPanelConfigured()) {
            return;
        }
        if (!pushInFlight.compareAndSet(false, true)) {
            if (force) {
                dirtyDuringPush.set(true);
            }
            return;
        }
        try {
            final String motd = motdSupplier == null ? "" : MotdTracker.sanitizeMotd(nonNull(motdSupplier.get()));
            final int players = onlinePlayersSupplier == null ? 0 : onlinePlayersSupplier.getAsInt();
            final int max = maxPlayersSupplier == null ? 0 : maxPlayersSupplier.getAsInt();
            final boolean draining = drainingSupplier != null && drainingSupplier.getAsBoolean();
            final ReadinessSnapshot readiness = resolveReadiness();
            final boolean readinessBlocking = readiness.state().isBlocking();
            final String readinessState = readiness.state().name();
            final String readinessReason = Strings.isBlank(readiness.reason()) ? null : readiness.reason();
            final Boolean pluginLocalJoinable = localState.localJoinable();
            final Boolean localJoinable = (readinessBlocking || draining)
                    ? Boolean.FALSE
                    : (pluginLocalJoinable != null ? pluginLocalJoinable : Boolean.TRUE);
            final boolean effectiveJoinable = !readinessBlocking
                    && localState.effectiveJoinable(draining, players, max);
            final String customState = localState.customState();
            final String gameGroup = localState.gameGroup();
            final String mapName = localState.mapName();
            final ServerTelemetryCollector.Snapshot telemetry =
                    telemetrySupplier == null ? null : telemetrySupplier.get();
            final double tps1m = telemetry == null ? Double.NaN : telemetry.tps1m;

            if (!force && unchanged(
                    motd, players, max, draining, localJoinable, customState, gameGroup, mapName,
                    readinessState, readinessReason, tps1m, nowMs)) {
                return;
            }
            pushStatus(
                    config, motd, players, max, draining, effectiveJoinable, localJoinable,
                    customState, gameGroup, mapName, readinessState, readinessReason, telemetry, nowMs);
        } finally {
            pushInFlight.set(false);
            if (dirtyDuringPush.compareAndSet(true, false)) {
                triggerDebounced();
            }
        }
    }

    private ReadinessSnapshot resolveReadiness() {
        ReadinessSnapshot snap = readinessSupplier == null ? null : readinessSupplier.get();
        return snap == null ? ReadinessSnapshot.disabled() : snap;
    }

    private boolean unchanged(
            String motd,
            int players,
            int max,
            boolean draining,
            Boolean localJoinable,
            String customState,
            String gameGroup,
            String mapName,
            String readinessState,
            String readinessReason,
            double tps1m,
            long nowMs
    ) {
        if (lastPushAtMs == 0L || (nowMs - lastPushAtMs) >= HEARTBEAT_INTERVAL_MS) {
            return false;
        }
        if (lastDrainingSent == null || lastDrainingSent.booleanValue() != draining) {
            return false;
        }
        if (!Objects.equals(lastLocalJoinableSent, localJoinable)) {
            return false;
        }
        if (!Objects.equals(lastCustomStateSent, customState)) {
            return false;
        }
        if (!Objects.equals(lastGameGroupSent, gameGroup)) {
            return false;
        }
        if (!Objects.equals(lastMapNameSent, mapName)) {
            return false;
        }
        if (!Objects.equals(lastReadinessStateSent, readinessState)) {
            return false;
        }
        if (!Objects.equals(lastReadinessReasonSent, readinessReason)) {
            return false;
        }
        if (!Double.isNaN(tps1m) && !Double.isNaN(lastTps1mSent)
                && Math.abs(tps1m - lastTps1mSent) >= TPS_SIGNIFICANT_DELTA) {
            return false;
        }
        return motd.equals(lastMotdSent) && players == lastPlayersSent && max == lastMaxSent;
    }

    private void pushStatus(
            AeroConfig cfg,
            String motd,
            int players,
            int max,
            boolean draining,
            boolean effectiveJoinable,
            Boolean localJoinable,
            String customState,
            String gameGroup,
            String mapName,
            String readinessState,
            String readinessReason,
            ServerTelemetryCollector.Snapshot telemetry,
            long nowMs
    ) {
        try {
            PanelClient client = clientFactory == null ? null : clientFactory.apply(cfg);
            if (client == null) {
                return;
            }
            ModuleReport modules = moduleReport.get();
            if (modules.isStarting()) {
                return; // Aero asks for the next push as soon as the modules are up.
            }
            SelfStatusRequest req = new SelfStatusRequest(motd, players, max);
            req.setDraining(Boolean.valueOf(draining));
            req.setJoinable(Boolean.valueOf(effectiveJoinable));
            req.setLocalJoinable(localJoinable);
            req.setCustomState(customState);
            req.setGameGroup(gameGroup);
            req.setMapName(mapName);
            req.setReadinessState(readinessState);
            req.setReadinessReason(readinessReason);
            req.setModuleReport(modules);
            if (telemetry != null) {
                req.setTps(telemetry.tpsArray());
                req.setMspt(telemetry.mspt);
                req.setHeapUsedMb(Long.valueOf(telemetry.heapUsedMb));
                req.setHeapMaxMb(Long.valueOf(telemetry.heapMaxMb));
            }
            client.postSelfStatus(req);
            lastMotdSent = motd;
            lastPlayersSent = players;
            lastMaxSent = max;
            lastDrainingSent = Boolean.valueOf(draining);
            lastLocalJoinableSent = localJoinable;
            lastCustomStateSent = customState;
            lastGameGroupSent = gameGroup;
            lastMapNameSent = mapName;
            lastReadinessStateSent = readinessState;
            lastReadinessReasonSent = readinessReason;
            lastTps1mSent = telemetry == null ? Double.NaN : telemetry.tps1m;
            lastPushAtMs = nowMs;
            consecutiveFailures = 0;
            nextAllowedAttemptAtMs = 0L;
        } catch (PanelNotConfiguredException ignored) {
            // nothing to do
        } catch (PanelApiException e) {
            recordFailure();
            logger.log(Level.FINE, "self/status push failed: HTTP " + e.statusCode() + " " + e.getMessage());
        } catch (RuntimeException e) {
            recordFailure();
            logger.log(Level.FINE, "self/status push failed", e);
        }
    }

    private void recordFailure() {
        int failures = ++consecutiveFailures;
        int shift = Math.min(failures, 4);
        long backoffMs = Math.min(MAX_BACKOFF_MS, PERIOD_MS << shift);
        nextAllowedAttemptAtMs = System.currentTimeMillis() + backoffMs;
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}
