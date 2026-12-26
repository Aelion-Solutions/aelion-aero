package com.aelion.aero.common.security;

import com.aelion.aero.common.config.AeroConfig.ApiWhitelistConfig;
import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Enforces {@code api.whitelist} for callers of {@code AeroFleetService}.
 *
 * <p>Uses Java 9+ {@code StackWalker(RETAIN_CLASS_REFERENCE)} reflectively so this class stays
 * bytecode-compatible with Java 8 while resolving exact caller {@link Class} objects (and their
 * owning plugin classloaders) on modern Paper/Java runtimes.
 */
public final class ApiWhitelistGuard {

    private static final long WARN_COOLDOWN_MS = 60_000L;
    private static final int MAX_WARN_ENTRIES = 1024;
    private static final StackWalkerBridge STACK_WALKER = StackWalkerBridge.tryCreate();

    private final Supplier<ApiWhitelistConfig> configSupplier;
    private final Function<Class<?>, String> pluginNameResolver;
    private final BiConsumer<String, Throwable> logger;
    private final Map<String, Long> lastWarningAt = new ConcurrentHashMap<String, Long>();

    public ApiWhitelistGuard(
            Supplier<ApiWhitelistConfig> configSupplier,
            Function<Class<?>, String> pluginNameResolver,
            BiConsumer<String, Throwable> logger
    ) {
        this.configSupplier = configSupplier;
        this.pluginNameResolver = pluginNameResolver;
        this.logger = logger;
    }

    /**
     * Gate an {@code AeroFleetService} method invoked through the call stack.
     */
    public void checkAccess(String methodName, boolean readOnly) {
        ApiWhitelistConfig cfg = configSupplier == null ? null : configSupplier.get();
        if (cfg == null || !cfg.enabled()) {
            return;
        }
        if (readOnly && cfg.allowReadWithoutWhitelist()) {
            return;
        }
        CallerInfo caller = resolveCaller();
        if (caller.internalOnly) {
            return;
        }
        String pluginName = null;
        if (caller.callerClass != null && pluginNameResolver != null) {
            try {
                pluginName = pluginNameResolver.apply(caller.callerClass);
            } catch (Throwable ignored) {
                pluginName = null;
            }
        }
        enforce(cfg, methodName, caller.className, pluginName);
    }

    /**
     * Deterministic overload for unit tests and direct callers with known caller metadata.
     */
    public void checkCaller(String methodName, boolean readOnly, String className, String pluginName) {
        ApiWhitelistConfig cfg = configSupplier == null ? null : configSupplier.get();
        if (cfg == null || !cfg.enabled()) {
            return;
        }
        if (readOnly && cfg.allowReadWithoutWhitelist()) {
            return;
        }
        if (isInternalAeroClass(className)) {
            return;
        }
        enforce(cfg, methodName, className, pluginName);
    }

    private void enforce(ApiWhitelistConfig cfg, String methodName, String className, String pluginName) {
        if (cfg.isAllowed(pluginName, className)) {
            return;
        }
        String who = formatCaller(pluginName, className);
        String msg = "Unauthorized AeroFleetService." + methodName + " call from " + who
                + " (not listed in api.whitelist.allowed-plugins or api.whitelist.allowed-packages)";
        logRateLimited(who + "#" + methodName, msg);
        if (cfg.mode() == ApiWhitelistConfig.Mode.ENFORCE) {
            throw new SecurityException(msg);
        }
    }

    private void logRateLimited(String key, String message) {
        if (logger == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Long prev = lastWarningAt.get(key);
        if (prev == null || (now - prev) >= WARN_COOLDOWN_MS) {
            if (lastWarningAt.size() >= MAX_WARN_ENTRIES) {
                pruneExpiredWarnings(now);
            }
            if (lastWarningAt.size() < MAX_WARN_ENTRIES || lastWarningAt.containsKey(key)) {
                lastWarningAt.put(key, now);
            }
            logger.accept(message, null);
        }
    }

    private void pruneExpiredWarnings(long now) {
        Iterator<Map.Entry<String, Long>> it = lastWarningAt.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> entry = it.next();
            Long ts = entry.getValue();
            if (ts == null || (now - ts) >= WARN_COOLDOWN_MS) {
                it.remove();
            }
        }
        if (lastWarningAt.size() >= MAX_WARN_ENTRIES) {
            lastWarningAt.clear();
        }
    }

    private CallerInfo resolveCaller() {
        if (STACK_WALKER != null) {
            StackWalkerBridge.WalkResult walk = STACK_WALKER.findFirstCaller();
            if (!walk.failed) {
                if (walk.callerClass == null || isInternalAeroClass(walk.callerClass.getName())) {
                    return new CallerInfo(walk.callerClass,
                            walk.callerClass == null ? null : walk.callerClass.getName(), true);
                }
                return new CallerInfo(walk.callerClass, walk.callerClass.getName(), false);
            }
            // Reflective StackWalker failure: fall back to Throwable stack trace instead of failing open.
        }
        return resolveCallerFromThrowable();
    }

    private CallerInfo resolveCallerFromThrowable() {
        try {
            StackTraceElement[] trace = new Throwable().getStackTrace();
            if (trace == null || trace.length == 0) {
                // Fail-closed when stack trace is unavailable.
                return new CallerInfo(null, null, false);
            }
            for (StackTraceElement frame : trace) {
                String name = frame.getClassName();
                if (!shouldSkipPlumbingFrame(name)) {
                    if (isInternalAeroClass(name)) {
                        return new CallerInfo(null, name, true);
                    }
                    Class<?> resolved = tryLoadClass(name);
                    return new CallerInfo(resolved, name, false);
                }
            }
            return new CallerInfo(null, null, true);
        } catch (Throwable ignored) {
            return new CallerInfo(null, null, false);
        }
    }

    private static Class<?> tryLoadClass(String name) {
        try {
            return Class.forName(name, false, ApiWhitelistGuard.class.getClassLoader());
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean shouldSkipPlumbingFrame(String className) {
        if (className == null || className.isEmpty()) {
            return true;
        }
        return className.equals(ApiWhitelistGuard.class.getName())
                || className.startsWith(ApiWhitelistGuard.class.getName() + "$")
                || className.equals("com.aelion.aero.bukkit.BukkitFleetService")
                || className.startsWith("com.aelion.aero.bukkit.BukkitFleetService$")
                || className.startsWith("java.")
                || className.startsWith("javax.")
                || className.startsWith("jdk.")
                || className.startsWith("sun.")
                || className.startsWith("com.sun.")
                || className.startsWith("org.bukkit.")
                || className.startsWith("io.papermc.")
                || className.startsWith("com.destroystokyo.paper.")
                || className.startsWith("net.minecraft.")
                || className.startsWith("com.mojang.")
                || className.startsWith("com.velocitypowered.")
                || className.startsWith("net.md_5.bungee.");
    }

    static boolean shouldSkipFrame(String className) {
        if (className == null || className.isEmpty()) {
            return true;
        }
        return isInternalAeroClass(className) || shouldSkipPlumbingFrame(className);
    }

    static boolean isInternalAeroClass(String className) {
        return className != null && className.startsWith("com.aelion.aero.");
    }

    private static String formatCaller(String pluginName, String className) {
        String p = pluginName == null || pluginName.trim().isEmpty() ? "<unknown-plugin>" : pluginName.trim();
        String c = className == null || className.trim().isEmpty() ? "<unknown-class>" : className.trim();
        return "plugin='" + p + "' class='" + c + "'";
    }

    private static final class CallerInfo {
        final Class<?> callerClass;
        final String className;
        final boolean internalOnly;

        CallerInfo(Class<?> callerClass, String className, boolean internalOnly) {
            this.callerClass = callerClass;
            this.className = className;
            this.internalOnly = internalOnly;
        }
    }

    /**
     * Reflective bridge to {@code java.lang.StackWalker} so Java 8 compilation succeeds cleanly.
     * Looks up {@code getDeclaringClass()} on the public {@code StackWalker$StackFrame} interface
     * rather than the package-private runtime implementation class (JPMS-safe on Java 9-25+).
     */
    private static final class StackWalkerBridge {
        private final Object walker;
        private final Method walkMethod;
        private final Method getDeclaringClassMethod;

        private StackWalkerBridge(Object walker, Method walkMethod, Method getDeclaringClassMethod) {
            this.walker = walker;
            this.walkMethod = walkMethod;
            this.getDeclaringClassMethod = getDeclaringClassMethod;
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        static StackWalkerBridge tryCreate() {
            try {
                Class<?> swClass = Class.forName("java.lang.StackWalker");
                Class<?> optionClass = Class.forName("java.lang.StackWalker$Option");
                Class<?> frameInterface = Class.forName("java.lang.StackWalker$StackFrame");
                Object retain = Enum.valueOf((Class<Enum>) optionClass, "RETAIN_CLASS_REFERENCE");
                Object instance = swClass.getMethod("getInstance", optionClass).invoke(null, retain);
                Method walk = swClass.getMethod("walk", Function.class);
                Method getDeclaringClass = frameInterface.getMethod("getDeclaringClass");
                return new StackWalkerBridge(instance, walk, getDeclaringClass);
            } catch (Throwable ignored) {
                return null;
            }
        }

        WalkResult findFirstCaller() {
            final AtomicBoolean failed = new AtomicBoolean(false);
            try {
                Function<java.util.stream.Stream<?>, Class<?>> fn = stream -> stream
                        .map(frame -> {
                            try {
                                return (Class<?>) getDeclaringClassMethod.invoke(frame);
                            } catch (Throwable t) {
                                failed.set(true);
                                throw new IllegalStateException("StackFrame reflection failed", t);
                            }
                        })
                        .filter(cls -> cls != null && !shouldSkipPlumbingFrame(cls.getName()))
                        .findFirst()
                        .orElse(null);
                Class<?> found = (Class<?>) walkMethod.invoke(walker, fn);
                if (failed.get()) {
                    return WalkResult.failed();
                }
                return WalkResult.ok(found);
            } catch (Throwable ignored) {
                return WalkResult.failed();
            }
        }

        static final class WalkResult {
            final Class<?> callerClass;
            final boolean failed;

            private WalkResult(Class<?> callerClass, boolean failed) {
                this.callerClass = callerClass;
                this.failed = failed;
            }

            static WalkResult ok(Class<?> callerClass) {
                return new WalkResult(callerClass, false);
            }

            static WalkResult failed() {
                return new WalkResult(null, true);
            }
        }
    }
}
