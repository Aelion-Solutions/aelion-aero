package com.aelion.aero.module;

import java.time.Duration;

/**
 * Runs tasks for a module. Errors are logged; a repeating task keeps running after one.
 *
 * <p>On Bukkit, all methods except {@link #runAsync} use the server thread and round delays up to
 * full ticks. Proxies have no main thread, so every task runs on a worker thread there.
 */
public interface ModuleScheduler {

    /**
     * @param task task to run soon
     * @return handle to cancel it
     */
    ModuleTask run(Runnable task);

    /**
     * @param task  task to run once
     * @param delay time to wait first
     * @return handle to cancel it
     */
    ModuleTask runLater(Runnable task, Duration delay);

    /**
     * @param task   task to run again and again
     * @param delay  time before the first run
     * @param period time between runs, longer than zero
     * @return handle to cancel it
     */
    ModuleTask runRepeating(Runnable task, Duration delay, Duration period);

    /**
     * @param task task to run on a worker thread
     * @return handle to cancel it
     */
    ModuleTask runAsync(Runnable task);
}
