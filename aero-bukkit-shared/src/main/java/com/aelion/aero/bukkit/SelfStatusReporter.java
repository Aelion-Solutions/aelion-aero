package com.aelion.aero.bukkit;

import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.api.PanelApiException;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.api.PanelNotConfiguredException;
import com.aelion.aero.common.api.SelfStatusRequest;
import com.aelion.aero.common.config.AeroConfig;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Periodically pushes live MOTD, player counts, TPS/MSPT telemetry, and drain state to
 * {@code POST /api/aero/v1/self/status}.
 *
 * <p>Runs on {@link AeroIo}, not the Bukkit primary thread.
 */
public final class SelfStatusReporter {

    private static final long PERIOD_MS = 3_000L;
    private static final long HEARTBEAT_INTERVAL_MS = 30_000L;
    private static final long MAX_BACKOFF_MS = 30_000L;
    private static final double TPS_SIGNIFICANT_DELTA = 1.0;

    private final AtomicReference<AeroConfig> configRef;
    private final MotdTracker motdTracker;
    private final OnlineRoster roster;
    private final ServerTelemetryCollector telemetryCollector;
    private final BukkitDrainManager drainManager;
    private final Supplier<PanelHttp> panelHttp;
    private final AeroIo aeroIo;
    private final Logger logger;
    private final AtomicBoolean pushInFlight = new AtomicBoolean(false);
    private final AtomicReference<ScheduledFuture<?>> taskRef = new AtomicReference<ScheduledFuture<?>>();

    private volatile String lastMotdSent;
    private volatile int lastPlayersSent = Integer.MIN_VALUE;
    private volatile int lastMaxSent = Integer.MIN_VALUE;
    private volatile Boolean lastDrainingSent;
    private volatile double lastTps1mSent = Double.NaN;
    private volatile long lastPushAtMs;
    private volatile int consecutiveFailures;
    private volatile long nextAllowedAttemptAtMs;

    SelfStatusReporter(
            AtomicReference<AeroConfig> configRef,
            MotdTracker motdTracker,
            OnlineRoster roster,
            ServerTelemetryCollector telemetryCollector,
            BukkitDrainManager drainManager,
            Supplier<PanelHttp> panelHttp,
            AeroIo aeroIo,
            Logger logger
    ) {
        this.configRef = configRef;
        this.motdTracker = motdTracker;
        this.roster = roster;
        this.telemetryCollector = telemetryCollector;
        this.drainManager = drainManager;
        this.panelHttp = panelHttp;
        this.aeroIo = aeroIo;
        this.logger = logger;
    }

    public synchronized void start() {
        stop();
        if (aeroIo == null) {
            return;
        }
        ScheduledFuture<?> future = aeroIo.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                schedulePush(false);
            }
        }, PERIOD_MS, PERIOD_MS, TimeUnit.MILLISECONDS);
        taskRef.set(future);
    }

    public synchronized void stop() {
        ScheduledFuture<?> existing = taskRef.getAndSet(null);
        if (existing != null) {
            existing.cancel(false);
        }
    }

    /**
     * Trigger an immediate asynchronous status push (e.g., when drain state changes).
     */
    void triggerNow() {
        if (aeroIo == null) {
            return;
        }
        try {
            aeroIo.executor().execute(new Runnable() {
                @Override
                public void run() {
                    schedulePush(true);
                }
            });
        } catch (RuntimeException ignored) {
            // executor shut down
        }
    }

    private void schedulePush(boolean force) {
        long nowMs = System.currentTimeMillis();
        if (!force && nowMs < nextAllowedAttemptAtMs) {
            return;
        }
        AeroConfig config = configRef.get();
        if (config == null || !config.isPanelConfigured() || pushInFlight.get()) {
            return;
        }
        final String motd = motdTracker.motd();
        final int players = roster.size();
        final int max = roster.maxPlayers();
        final boolean draining = drainManager != null && drainManager.isDraining();
        final ServerTelemetryCollector.Snapshot telemetry =
                telemetryCollector == null ? null : telemetryCollector.snapshot();
        final double tps1m = telemetry == null ? Double.NaN : telemetry.tps1m;

        if (!force && unchanged(motd, players, max, draining, tps1m, nowMs)) {
            return;
        }
        if (!pushInFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            pushStatus(config, motd, players, max, draining, telemetry, nowMs);
        } finally {
            pushInFlight.set(false);
        }
    }

    private boolean unchanged(
            String motd,
            int players,
            int max,
            boolean draining,
            double tps1m,
            long nowMs
    ) {
        if (lastPushAtMs == 0L || (nowMs - lastPushAtMs) >= HEARTBEAT_INTERVAL_MS) {
            return false;
        }
        if (lastDrainingSent == null || lastDrainingSent.booleanValue() != draining) {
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
            ServerTelemetryCollector.Snapshot telemetry,
            long nowMs
    ) {
        try {
            PanelHttp http = panelHttp == null ? null : panelHttp.get();
            if (http == null) {
                return;
            }
            PanelClient client = http.panelClient(cfg);
            SelfStatusRequest req = new SelfStatusRequest(motd, players, max);
            req.setDraining(Boolean.valueOf(draining));
            req.setJoinable(Boolean.valueOf(!draining));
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
}
