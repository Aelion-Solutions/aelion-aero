package com.aelion.aero.bukkit;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Collects 1m/5m/15m TPS, MSPT, and JVM heap telemetry on the main thread and publishes an
 * immutable snapshot for lock-free reads from HTTP control threads and {@link SelfStatusReporter}.
 *
 * <p>Uses cached reflection for Paper's {@code Bukkit.getTPS()} and
 * {@code Bukkit.getAverageTickTime()} so this class compiles cleanly against Spigot 1.8.8 / Java 8
 * while providing native Paper telemetry on modern servers and a lightweight rolling fallback on
 * older Spigot builds.
 */
final class ServerTelemetryCollector {

    private static final long SAMPLE_PERIOD_TICKS = 20L;
    private static final double EXP_1M = 1.0 - Math.exp(-1.0 / 60.0);
    private static final double EXP_5M = 1.0 - Math.exp(-1.0 / 300.0);
    private static final double EXP_15M = 1.0 - Math.exp(-1.0 / 900.0);

    private static final Method GET_TPS_METHOD = findMethod(Bukkit.class, "getTPS");
    private static final Method SERVER_GET_TPS_METHOD = findMethod(Server.class, "getTPS");
    private static final Method GET_AVG_TICK_TIME_METHOD = findMethod(Bukkit.class, "getAverageTickTime");
    private static final Method SERVER_GET_AVG_TICK_TIME_METHOD = findMethod(Server.class, "getAverageTickTime");

    private final AtomicReference<Snapshot> latest = new AtomicReference<Snapshot>(Snapshot.initial());
    private final BukkitTask task;

    private long lastSampleNanos;
    private double fallback1m = 20.0;
    private double fallback5m = 20.0;
    private double fallback15m = 20.0;

    ServerTelemetryCollector(JavaPlugin plugin) {
        this.lastSampleNanos = System.nanoTime();
        sampleNow();
        this.task = plugin.getServer().getScheduler().runTaskTimer(
                plugin,
                new Runnable() {
                    @Override
                    public void run() {
                        sampleNow();
                    }
                },
                SAMPLE_PERIOD_TICKS,
                SAMPLE_PERIOD_TICKS
        );
    }

    Snapshot snapshot() {
        return latest.get();
    }

    void stop() {
        if (task != null) {
            task.cancel();
        }
    }

    private void sampleNow() {
        long nowNanos = System.nanoTime();
        long elapsedNanos = nowNanos - lastSampleNanos;
        lastSampleNanos = nowNanos;

        double[] nativeTps = readNativeTps();
        double tps1m;
        double tps5m;
        double tps15m;
        if (nativeTps != null && nativeTps.length >= 3) {
            tps1m = clampTps(nativeTps[0]);
            tps5m = clampTps(nativeTps[1]);
            tps15m = clampTps(nativeTps[2]);
        } else {
            double instantTps = 20.0;
            if (elapsedNanos > 0L) {
                double elapsedSeconds = elapsedNanos / 1_000_000_000.0;
                instantTps = clampTps(SAMPLE_PERIOD_TICKS / elapsedSeconds);
            }
            fallback1m += EXP_1M * (instantTps - fallback1m);
            fallback5m += EXP_5M * (instantTps - fallback5m);
            fallback15m += EXP_15M * (instantTps - fallback15m);
            tps1m = round2(fallback1m);
            tps5m = round2(fallback5m);
            tps15m = round2(fallback15m);
        }

        Double mspt = readNativeMspt();
        if (mspt == null && elapsedNanos > 0L) {
            double avgMs = (elapsedNanos / 1_000_000.0) / SAMPLE_PERIOD_TICKS;
            if (!Double.isNaN(avgMs) && !Double.isInfinite(avgMs) && avgMs >= 0.0) {
                mspt = Double.valueOf(round2(avgMs));
            }
        }

        Runtime rt = Runtime.getRuntime();
        long usedMb = Math.max(0L, (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L));
        long maxMb = Math.max(0L, rt.maxMemory() / (1024L * 1024L));

        latest.set(new Snapshot(tps1m, tps5m, tps15m, mspt, usedMb, maxMb));
    }

    private static double[] readNativeTps() {
        try {
            if (GET_TPS_METHOD != null) {
                Object out = GET_TPS_METHOD.invoke(null);
                if (out instanceof double[]) {
                    return (double[]) out;
                }
            }
            if (SERVER_GET_TPS_METHOD != null && Bukkit.getServer() != null) {
                Object out = SERVER_GET_TPS_METHOD.invoke(Bukkit.getServer());
                if (out instanceof double[]) {
                    return (double[]) out;
                }
            }
        } catch (Throwable ignored) {
            // Fall back to tick-delta sampler
        }
        return null;
    }

    private static Double readNativeMspt() {
        try {
            if (GET_AVG_TICK_TIME_METHOD != null) {
                Object out = GET_AVG_TICK_TIME_METHOD.invoke(null);
                if (out instanceof Number) {
                    return sanitizeMspt(((Number) out).doubleValue());
                }
            }
            if (SERVER_GET_AVG_TICK_TIME_METHOD != null && Bukkit.getServer() != null) {
                Object out = SERVER_GET_AVG_TICK_TIME_METHOD.invoke(Bukkit.getServer());
                if (out instanceof Number) {
                    return sanitizeMspt(((Number) out).doubleValue());
                }
            }
        } catch (Throwable ignored) {
            // Fall back to tick-delta sampler
        }
        return null;
    }

    private static Double sanitizeMspt(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value) || value < 0.0) {
            return null;
        }
        return Double.valueOf(round2(value));
    }

    private static double clampTps(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return 20.0;
        }
        if (value < 0.0) {
            return 0.0;
        }
        if (value > 20.0) {
            return 20.0;
        }
        return round2(value);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static Method findMethod(Class<?> owner, String name) {
        try {
            return owner.getMethod(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static final class Snapshot {
        final double tps1m;
        final double tps5m;
        final double tps15m;
        final Double mspt;
        final long heapUsedMb;
        final long heapMaxMb;

        Snapshot(double tps1m, double tps5m, double tps15m, Double mspt, long heapUsedMb, long heapMaxMb) {
            this.tps1m = tps1m;
            this.tps5m = tps5m;
            this.tps15m = tps15m;
            this.mspt = mspt;
            this.heapUsedMb = heapUsedMb;
            this.heapMaxMb = heapMaxMb;
        }

        double[] tpsArray() {
            return new double[] {tps1m, tps5m, tps15m};
        }

        static Snapshot initial() {
            Runtime rt = Runtime.getRuntime();
            long usedMb = Math.max(0L, (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L));
            long maxMb = Math.max(0L, rt.maxMemory() / (1024L * 1024L));
            return new Snapshot(20.0, 20.0, 20.0, null, usedMb, maxMb);
        }
    }
}
