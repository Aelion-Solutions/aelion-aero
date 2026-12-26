package com.aelion.aero.common;

import java.io.Closeable;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Single daemon thread for Aero panel I/O (fleet refresh, self-status).
 *
 * <p>Not a Bukkit scheduler. Tasks must not touch world/player APIs.
 */
public final class AeroIo implements Closeable {

    private static final Logger FALLBACK_LOGGER = Logger.getLogger(AeroIo.class.getName());

    private final ScheduledThreadPoolExecutor executor;
    private final BiConsumer<String, Throwable> errorLogger;

    public AeroIo() {
        this(null);
    }

    public AeroIo(BiConsumer<String, Throwable> errorLogger) {
        this.errorLogger = errorLogger;
        this.executor = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "aero-io");
            t.setDaemon(true);
            return t;
        });
        this.executor.setRemoveOnCancelPolicy(true);
        this.executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        this.executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
    }

    public ScheduledExecutorService executor() {
        return executor;
    }

    /**
     * Run {@code task} after {@code initialDelay}, then {@code period} after each completion.
     * Unexpected exceptions are logged so the schedule keeps running without silently swallowing faults.
     */
    public ScheduledFuture<?> scheduleWithFixedDelay(
            final Runnable task,
            long initialDelay,
            long period,
            TimeUnit unit
    ) {
        return executor.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                try {
                    task.run();
                } catch (VirtualMachineError fatal) {
                    throw fatal;
                } catch (Throwable t) {
                    if (errorLogger != null) {
                        errorLogger.accept("Uncaught error on aero-io task", t);
                    } else {
                        FALLBACK_LOGGER.log(Level.WARNING, "Uncaught error on aero-io task", t);
                    }
                }
            }
        }, initialDelay, period, unit);
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
