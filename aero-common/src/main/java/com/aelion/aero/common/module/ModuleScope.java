package com.aelion.aero.common.module;

import com.aelion.aero.common.util.Strings;
import com.aelion.aero.module.ModuleLogger;
import com.aelion.aero.module.ModuleTask;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;

/**
 * One running module: runs its code so that errors stay contained, and keeps track of what it
 * registered so that everything can be removed again.
 */
public final class ModuleScope {

    /** Writes a line to the server log. */
    public interface Log {
        void write(Level level, String message, Throwable error);
    }

    /** Hands a task to the platform's scheduler and returns how to cancel it there. */
    public interface Schedule {
        Runnable start(Runnable task);
    }

    private final ModuleClassLoader loader;
    private final Log log;
    private final String prefix;
    private final Object lock = new Object();
    private final Set<Runnable> cleanups = new LinkedHashSet<Runnable>();
    private boolean closed;

    ModuleScope(ModuleClassLoader loader, String name, Log log) {
        this.loader = loader;
        this.log = log;
        this.prefix = "[" + Strings.sanitizeForLog(name, 64) + "] ";
    }

    /** Run module code. Errors are logged. */
    public void run(String what, final Runnable code) {
        call(what, null, () -> {
            code.run();
            return null;
        });
    }

    /** Run module code and return its result, or {@code fallback} after an error, which is logged. */
    public <T> T call(String what, T fallback, ModuleCaller.Call<T> code) {
        try {
            return callOrThrow(code);
        } catch (Throwable e) {
            // Also StackOverflowError and the like: a bug in a module must not stop the server.
            write(log, Level.SEVERE, prefix + "Error in " + what, e);
            return fallback;
        }
    }

    /** Log an error that module code made. Its message comes from the module too and may fail. */
    static void write(Log log, Level level, String message, Throwable error) {
        try {
            log.write(level, message, error);
        } catch (Throwable e) {
            log.write(level, message + " (" + error.getClass().getName() + ")", null);
        }
    }

    <T> T callOrThrow(ModuleCaller.Call<T> code) throws Exception {
        return ModuleCaller.call(loader, code);
    }

    /**
     * Remember how to remove something that was just registered.
     *
     * @return the same cleanup, for {@link #forget}
     * @throws IllegalStateException if the module has stopped; the cleanup has run then
     */
    public Runnable onClose(Runnable cleanup) {
        synchronized (lock) {
            if (!closed) {
                cleanups.add(cleanup);
                return cleanup;
            }
        }
        cleanup.run();
        throw stopped();
    }

    /** Throws if the module has stopped. Call it before registering something. */
    public void requireOpen() {
        synchronized (lock) {
            if (closed) {
                throw stopped();
            }
        }
    }

    void forget(Runnable cleanup) {
        synchronized (lock) {
            cleanups.remove(cleanup);
        }
    }

    private static IllegalStateException stopped() {
        return new IllegalStateException("The module has stopped");
    }

    /** Remove everything the module registered, newest first. */
    void close() {
        List<Runnable> pending;
        synchronized (lock) {
            closed = true;
            pending = new ArrayList<Runnable>(cleanups);
            cleanups.clear();
        }
        Collections.reverse(pending);
        for (Runnable cleanup : pending) {
            try {
                cleanup.run();
            } catch (Throwable e) {
                write(log, Level.WARNING, prefix + "Could not remove everything the module registered", e);
            }
        }
    }

    /** Schedule a task that is cancelled when the module stops. */
    public ModuleTask schedule(Runnable task, boolean repeating, Schedule platform) {
        if (task == null) {
            throw new IllegalArgumentException("task is null");
        }
        ScopedTask scoped = new ScopedTask(task, repeating);
        onClose(scoped.cancel);
        try {
            scoped.started(platform.start(scoped));
        } catch (RuntimeException e) {
            forget(scoped.cancel);
            throw e;
        }
        return scoped;
    }

    /** Milliseconds of a delay, never negative. */
    public static long millis(Duration delay) {
        return Math.max(0L, delay.toMillis());
    }

    ModuleLogger logger() {
        return new ModuleLogger() {
            @Override
            public void info(String message) {
                log.write(Level.INFO, prefix + message, null);
            }

            @Override
            public void warn(String message) {
                log.write(Level.WARNING, prefix + message, null);
            }

            @Override
            public void warn(String message, Throwable error) {
                log.write(Level.WARNING, prefix + message, error);
            }

            @Override
            public void error(String message, Throwable error) {
                log.write(Level.SEVERE, prefix + message, error);
            }
        };
    }

    private final class ScopedTask implements Runnable, ModuleTask {
        private final Runnable task;
        private final boolean repeating;
        private final Runnable cancel = this::cancel;
        private Runnable platformCancel;
        private volatile boolean cancelled;

        ScopedTask(Runnable task, boolean repeating) {
            this.task = task;
            this.repeating = repeating;
        }

        synchronized void started(Runnable platformCancel) {
            this.platformCancel = platformCancel;
            if (cancelled) {
                platformCancel.run();
            }
        }

        @Override
        public void run() {
            if (cancelled) {
                return;
            }
            if (!repeating) {
                forget(cancel);
            }
            ModuleScope.this.run("a scheduled task", task);
        }

        @Override
        public void cancel() {
            Runnable platform;
            synchronized (this) {
                if (cancelled) {
                    return;
                }
                cancelled = true;
                platform = platformCancel;
            }
            forget(cancel);
            if (platform != null) {
                platform.run();
            }
        }

        @Override
        public boolean cancelled() {
            return cancelled;
        }
    }
}
