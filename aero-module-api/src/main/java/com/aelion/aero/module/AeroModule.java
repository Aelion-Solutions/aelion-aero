package com.aelion.aero.module;

/**
 * Start class of a module, named per platform under {@code main} in {@code aero-module.json}.
 *
 * <p>Needs a public constructor without arguments. Aero creates one instance per server start.
 *
 * @param <C> the context the module needs, for example {@link ProxyModuleContext}
 */
public interface AeroModule<C extends ModuleContext> {

    /**
     * Start the module. Runs on the server thread on Bukkit.
     *
     * <p>If this throws, Aero removes everything registered through the context and reports the
     * module as failed. {@link #disable()} is not called then.
     *
     * @param context everything the module gets from Aero
     * @throws Exception if the module cannot run
     */
    void enable(C context) throws Exception;

    /**
     * Apply changed settings. {@link ModuleContext#config()} already returns the new values.
     *
     * @throws Exception if the new settings cannot be used
     */
    default void reload() throws Exception {
    }

    /**
     * Stop the module. Commands, listeners and tasks registered through the context are removed
     * right after this returns.
     *
     * @throws Exception if stopping fails; Aero logs it and goes on
     */
    default void disable() throws Exception {
    }
}
