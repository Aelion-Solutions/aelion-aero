package com.aelion.aero.common.module;

/**
 * Remembers which module's code is running on the current thread.
 *
 * <p>The class of a caller is not enough: with {@code scheduler.runAsync(fleet::refresh)} no class of
 * the module is on the stack, only Aero's. The access check would take such a call for Aero's own.
 */
public final class ModuleCaller {

    /** Code of a module. */
    public interface Call<T> {
        T run() throws Exception;
    }

    private static final ThreadLocal<ModuleClassLoader> CURRENT = new ThreadLocal<ModuleClassLoader>();

    private ModuleCaller() {
    }

    /** The module running on this thread, or {@code null}. */
    public static ModuleClassLoader current() {
        return CURRENT.get();
    }

    static <T> T call(ModuleClassLoader module, Call<T> call) throws Exception {
        ModuleClassLoader previous = CURRENT.get();
        CURRENT.set(module);
        try {
            return call.run();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }
}
