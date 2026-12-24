package com.aelion.aero.common.security;

import com.aelion.aero.common.config.AeroConfig.ApiWhitelistConfig;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
            lastWarningAt.put(key, now);
            logger.accept(message, null);
        }
    }

    private CallerInfo resolveCaller() {
        if (STACK_WALKER != null) {
            Class<?> found = STACK_WALKER.findExternalCaller();
            if (found != null) {
                return new CallerInfo(found, found.getName(), false);
            }
            return new CallerInfo(null, null, true);
        }
        StackTraceElement[] trace = new Throwable().getStackTrace();
        for (StackTraceElement frame : trace) {
            String name = frame.getClassName();
            if (!shouldSkipFrame(name)) {
                Class<?> resolved = tryLoadClass(name);
                return new CallerInfo(resolved, name, false);
            }
        }
        return new CallerInfo(null, null, true);
    }

    private static Class<?> tryLoadClass(String name) {
        try {
            return Class.forName(name, false, ApiWhitelistGuard.class.getClassLoader());
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean shouldSkipFrame(String className) {
        if (className == null || className.isEmpty()) {
            return true;
        }
        return isInternalAeroClass(className)
                || className.startsWith("java.")
                || className.startsWith("javax.")
                || className.startsWith("jdk.")
                || className.startsWith("sun.")
                || className.startsWith("com.sun.")
                || className.startsWith("org.bukkit.")
                || className.startsWith("io.papermc.")
                || className.startsWith("com.destroystokyo.paper.")
                || className.startsWith("net.minecraft.")
                || className.startsWith("com.velocitypowered.")
                || className.startsWith("net.md_5.bungee.");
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
     */
    private static final class StackWalkerBridge {
        private final Object walker;
        private final Method walkMethod;

        private StackWalkerBridge(Object walker, Method walkMethod) {
            this.walker = walker;
            this.walkMethod = walkMethod;
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        static StackWalkerBridge tryCreate() {
            try {
                Class<?> swClass = Class.forName("java.lang.StackWalker");
                Class<?> optionClass = Class.forName("java.lang.StackWalker$Option");
                Object retain = Enum.valueOf((Class<Enum>) optionClass, "RETAIN_CLASS_REFERENCE");
                Object instance = swClass.getMethod("getInstance", optionClass).invoke(null, retain);
                Method walk = swClass.getMethod("walk", Function.class);
                return new StackWalkerBridge(instance, walk);
            } catch (Throwable ignored) {
                return null;
            }
        }

        Class<?> findExternalCaller() {
            try {
                Function<java.util.stream.Stream<?>, Class<?>> fn = stream -> {
                    final Method[] getDeclaringClass = new Method[1];
                    return stream
                            .map(frame -> {
                                try {
                                    if (getDeclaringClass[0] == null) {
                                        getDeclaringClass[0] = frame.getClass().getMethod("getDeclaringClass");
                                    }
                                    return (Class<?>) getDeclaringClass[0].invoke(frame);
                                } catch (Throwable ignored) {
                                    return null;
                                }
                            })
                            .filter(cls -> cls != null && !shouldSkipFrame(cls.getName()))
                            .findFirst()
                            .orElse(null);
                };
                return (Class<?>) walkMethod.invoke(walker, fn);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
