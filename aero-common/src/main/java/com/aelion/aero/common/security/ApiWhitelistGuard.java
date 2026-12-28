package com.aelion.aero.common.security;

import com.aelion.aero.common.config.AeroConfig.ApiWhitelistConfig;
import com.aelion.aero.common.module.ModuleCaller;
import com.aelion.aero.common.module.ModuleClassLoader;
import com.aelion.aero.common.module.ModuleManager;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Enforces {@code api.whitelist} for callers of {@code AeroFleetService}.
 *
 * <p>Uses Java 9+ {@code StackWalker(RETAIN_CLASS_REFERENCE)} reflectively so this class stays
 * bytecode-compatible with Java 8 while verifying exact caller {@link Class} objects and their
 * defining {@link ClassLoader} provenance on modern Java runtimes.
 */
public final class ApiWhitelistGuard {

    private static final long WARN_COOLDOWN_MS = 60_000L;
    private static final int MAX_WARN_ENTRIES = 1024;
    private static final StackWalkerBridge STACK_WALKER = StackWalkerBridge.tryCreate();
    private static final ClassLoader AERO_CLASS_LOADER = ApiWhitelistGuard.class.getClassLoader();
    private static final ClassLoader PLATFORM_CLASS_LOADER = resolvePlatformClassLoader();
    private static final ClassLoader SYSTEM_CLASS_LOADER = resolveSystemClassLoader();
    private static final boolean RUNNING_ON_SYSTEM_CLASSPATH =
            AERO_CLASS_LOADER != null && AERO_CLASS_LOADER == SYSTEM_CLASS_LOADER;

    private final Supplier<ApiWhitelistConfig> configSupplier;
    private final Function<Class<?>, String> pluginNameResolver;
    private final BiConsumer<String, Throwable> logger;
    private volatile ModuleManager modules;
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
     * Name the manager whose modules {@code api.whitelist} may allow by id. Modules of any other
     * manager are refused: every plugin can create one, with any id it likes.
     */
    public void trustModules(ModuleManager modules) {
        this.modules = modules;
    }

    private boolean isTrusted(ClassLoader loader) {
        ModuleManager trusted = modules;
        return trusted != null && loader instanceof ModuleClassLoader
                && trusted.owns((ModuleClassLoader) loader);
    }

    /**
     * Gate an {@code AeroFleetService} method invoked through the call stack.
     *
     * <p>Fails closed when no non-plumbing caller frame can be resolved, verifies defining
     * {@link ClassLoader} identity for internal Aero exemptions and skipped runtime frames,
     * and inspects the full non-plumbing caller chain to prevent confused-deputy bypasses.
     */
    public void checkAccess(String methodName, boolean readOnly) {
        ApiWhitelistConfig cfg = configSupplier == null ? null : configSupplier.get();
        if (cfg == null || !cfg.enabled()) {
            return;
        }
        if (readOnly && cfg.allowReadWithoutWhitelist()) {
            return;
        }
        ModuleClassLoader module = ModuleCaller.current();
        if (module != null && !isTrusted(module)) {
            enforceDenied(cfg, methodName, null, "unknown module");
            return;
        }
        boolean moduleAllowed = module != null && isAllowedModule(cfg, module);
        CallerChain chain = resolveCallerChain();
        if (module != null && !moduleAllowed && !containsModule(chain, module)) {
            // None of the module's classes are on the stack, so allowed-packages cannot match either.
            enforceDenied(cfg, methodName, null, module.callerNames().get(0));
            return;
        }
        if (chain.callers.isEmpty()) {
            if (moduleAllowed) {
                return;
            }
            // Fail closed on empty / plumbing-only / unresolvable stacks.
            enforce(cfg, methodName, null, null);
            return;
        }
        boolean sawExternal = false;
        for (CallerFrame frame : chain.callers) {
            if (frame.genuineInternalAero) {
                continue;
            }
            sawExternal = true;
            if (moduleAllowed && isPartOf(module, frame)) {
                continue;
            }
            String pluginName = resolvePluginName(frame.callerClass);
            if (!isAllowedExternalCaller(cfg, frame.callerClass, frame.className, pluginName)) {
                enforceDenied(cfg, methodName, frame.className, pluginName);
                // In WARN mode, report the first unauthorized frame in the chain and return.
                return;
            }
        }
        if (!sawExternal && !chain.allVerifiedInternal) {
            enforce(cfg, methodName, null, null);
        }
    }

    /**
     * Strictly verify that the immediate non-plumbing caller chain originates from genuine
     * internal Aero classes loaded by the same {@link ClassLoader} as Aero itself.
     * Used to protect internal event constructors and bootstrap secret accessors.
     */
    public static void requireInternalAeroCaller(String operation) {
        CallerChain chain = resolveCallerChain();
        if (chain.callers.isEmpty()) {
            // Scheduler callbacks launched by Aero service inner classes (e.g.
            // BukkitFleetService$1.run -> new AeroFleetUpdateEvent) have only skipped Aero
            // service + platform plumbing frames on the stack. Allow only when at least one
            // Aero service origin frame loaded by Aero's own ClassLoader was verified.
            if (chain.sawVerifiedInternalAero) {
                return;
            }
            throw new SecurityException("Unauthorized internal Aero access (" + operation
                    + "): unable to verify caller identity");
        }
        for (CallerFrame frame : chain.callers) {
            if (!frame.genuineInternalAero) {
                String who = frame.className == null ? "<unknown-class>" : frame.className;
                throw new SecurityException("Unauthorized internal Aero access (" + operation
                        + ") from external caller '" + who + "'");
            }
        }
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
        // Only exempt internal Aero class names when plugin identity also matches AelionAero.
        if (isInternalAeroPackage(className) && isAeroPluginName(pluginName)) {
            return;
        }
        enforce(cfg, methodName, className, pluginName);
    }

    /**
     * Deterministic overload for tests verifying {@link ClassLoader} provenance directly.
     */
    public void checkCallerClass(String methodName, boolean readOnly, Class<?> callerClass) {
        ApiWhitelistConfig cfg = configSupplier == null ? null : configSupplier.get();
        if (cfg == null || !cfg.enabled()) {
            return;
        }
        if (readOnly && cfg.allowReadWithoutWhitelist()) {
            return;
        }
        if (callerClass == null) {
            enforce(cfg, methodName, null, null);
            return;
        }
        if (isGenuineInternalAeroClass(callerClass)) {
            return;
        }
        String pluginName = resolvePluginName(callerClass);
        if (!isAllowedExternalCaller(cfg, callerClass, callerClass.getName(), pluginName)) {
            enforceDenied(cfg, methodName, callerClass.getName(), pluginName);
        }
    }

    private String resolvePluginName(Class<?> callerClass) {
        if (callerClass == null || pluginNameResolver == null) {
            return null;
        }
        if (isTrusted(callerClass.getClassLoader())) {
            return ((ModuleClassLoader) callerClass.getClassLoader()).callerNames().get(0);
        }
        try {
            return pluginNameResolver.apply(callerClass);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean isAllowedExternalCaller(
            ApiWhitelistConfig cfg,
            Class<?> callerClass,
            String className,
            String pluginName
    ) {
        // Never allow an untrusted ClassLoader spoofing com.aelion.aero.* via package rules.
        if (isInternalAeroPackage(className)
                && (callerClass == null || callerClass.getClassLoader() != AERO_CLASS_LOADER)) {
            return false;
        }
        if (callerClass != null && callerClass.getClassLoader() instanceof ModuleClassLoader) {
            if (!isTrusted(callerClass.getClassLoader())) {
                return false;
            }
            for (String name : ((ModuleClassLoader) callerClass.getClassLoader()).callerNames()) {
                if (cfg.isAllowed(name, className)) {
                    return true;
                }
            }
            return false;
        }
        return cfg.isAllowed(pluginName, className);
    }

    private static boolean isAllowedModule(ApiWhitelistConfig cfg, ModuleClassLoader module) {
        for (String name : module.callerNames()) {
            if (cfg.isAllowed(name, null)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsModule(CallerChain chain, ModuleClassLoader module) {
        for (CallerFrame frame : chain.callers) {
            if (isPartOf(module, frame)) {
                return true;
            }
        }
        return false;
    }

    /** Java 8 stack traces have no class, only a name, so look it up in the module's JAR. */
    private static boolean isPartOf(ModuleClassLoader module, CallerFrame frame) {
        return frame.callerClass == null
                ? module.contains(frame.className)
                : frame.callerClass.getClassLoader() == module;
    }

    private void enforce(ApiWhitelistConfig cfg, String methodName, String className, String pluginName) {
        if (cfg.isAllowed(pluginName, className)) {
            return;
        }
        enforceDenied(cfg, methodName, className, pluginName);
    }

    private void enforceDenied(ApiWhitelistConfig cfg, String methodName, String className, String pluginName) {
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

    private static CallerChain resolveCallerChain() {
        if (STACK_WALKER != null) {
            StackWalkerBridge.WalkResult walk = STACK_WALKER.collectCallers();
            if (!walk.failed) {
                List<CallerFrame> frames = new ArrayList<CallerFrame>(walk.callers.size());
                boolean allInternal = !walk.callers.isEmpty();
                for (Class<?> cls : walk.callers) {
                    boolean genuine = isGenuineInternalAeroClass(cls);
                    if (!genuine) {
                        allInternal = false;
                    }
                    frames.add(new CallerFrame(cls, cls.getName(), genuine));
                }
                return new CallerChain(frames, allInternal, walk.sawVerifiedInternalAero);
            }
            // Reflective StackWalker failure: fall back to Throwable stack trace instead of failing open.
        }
        return resolveCallerChainFromThrowable();
    }

    private static CallerChain resolveCallerChainFromThrowable() {
        try {
            return resolveCallerChainFromTrace(new Throwable().getStackTrace());
        } catch (Throwable ignored) {
            return CallerChain.EMPTY;
        }
    }

    /**
     * Java 8 stack-trace fallback (also directly testable on Java 9+).
     * Never skips a frame by raw package/class name alone: every skipped plumbing frame MUST be
     * resolved via {@link #AERO_CLASS_LOADER} and pass {@link #isTrustedPlumbingFrame(Class)}.
     */
    static CallerChain resolveCallerChainFromTrace(StackTraceElement[] trace) {
        if (trace == null || trace.length == 0) {
            return CallerChain.EMPTY;
        }
        List<CallerFrame> frames = new ArrayList<CallerFrame>();
        boolean allInternal = true;
        boolean sawVerifiedService = false;
        for (StackTraceElement element : trace) {
            if (element == null) {
                continue;
            }
            String name = element.getClassName();
            Class<?> resolved = tryLoadFromAeroLoader(name);
            if (resolved != null
                    && resolved.getClassLoader() == AERO_CLASS_LOADER
                    && isAeroServiceOriginFrame(name)) {
                sawVerifiedService = true;
            }
            if (resolved != null && isTrustedPlumbingFrame(resolved)) {
                continue;
            }
            boolean genuine = isGenuineInternalAeroClass(resolved);
            if (!genuine) {
                allInternal = false;
            }
            frames.add(new CallerFrame(resolved, name, genuine));
        }
        if (frames.isEmpty()) {
            return new CallerChain(Collections.<CallerFrame>emptyList(), false, sawVerifiedService);
        }
        return new CallerChain(frames, allInternal, sawVerifiedService);
    }

    private static Class<?> tryLoadFromAeroLoader(String name) {
        try {
            return Class.forName(name, false, AERO_CLASS_LOADER);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Returns {@code true} only when {@code cls} belongs to {@code com.aelion.aero.*} AND was
     * defined by the exact same {@link ClassLoader} as {@link ApiWhitelistGuard}.
     */
    static boolean isGenuineInternalAeroClass(Class<?> cls) {
        return cls != null
                && cls.getClassLoader() == AERO_CLASS_LOADER
                && isInternalAeroPackage(cls.getName());
    }

    static boolean isInternalAeroClass(String className) {
        return isInternalAeroPackage(className);
    }

    private static boolean isInternalAeroPackage(String className) {
        return className != null && className.startsWith("com.aelion.aero.");
    }

    private static boolean isAeroPluginName(String pluginName) {
        if (pluginName == null) {
            return false;
        }
        String norm = pluginName.trim();
        return "AelionAero".equalsIgnoreCase(norm) || "aelionaero".equalsIgnoreCase(norm);
    }

    /**
     * ClassLoader-verified plumbing frame filter used by {@link StackWalkerBridge}.
     * Prevents third-party plugins from bypassing enforcement by defining classes inside
     * skipped packages (e.g., {@code org.bukkit.*}, {@code jdk.*}, or {@code com.aelion.aero.*}).
     */
    static boolean isTrustedPlumbingFrame(Class<?> cls) {
        if (cls == null) {
            return true;
        }
        String className = cls.getName();
        if (className == null || className.isEmpty()) {
            return true;
        }
        ClassLoader loader = cls.getClassLoader();
        // Guard & FleetService entry points are skipped only if loaded by Aero's own ClassLoader.
        if (isAeroGuardOrServiceFrame(className)) {
            return loader == AERO_CLASS_LOADER;
        }
        // JDK / JVM frames are skipped only if loaded by bootstrap or platform ClassLoader
        // (or if JVM-generated java.lang.reflect.Proxy stub in jdk.proxy*, which carries no
        // user bytecode of its own and fails closed if no non-plumbing frames remain).
        if (isJdkPackage(className)) {
            return isJdkClassLoader(loader)
                    || (className.startsWith("jdk.proxy") && java.lang.reflect.Proxy.isProxyClass(cls));
        }
        // Server / proxy engine frames are skipped only if loaded by an ancestor (or the same)
        // ClassLoader as Aero — never by a sibling/child third-party plugin loader.
        if (isPlatformRuntimePackage(className)) {
            return isSameOrAncestorLoader(AERO_CLASS_LOADER, loader);
        }
        // Test-runner frames are skipped ONLY when Aero itself is loaded on the JVM system
        // classpath (unit tests), NEVER in production plugin ClassLoaders. Even during unit tests,
        // arbitrary child URLClassLoaders defining org.junit.* are rejected; Gradle worker
        // implementation frames are skipped only when rooted in a genuine Gradle worker loader.
        if (isTestRunnerPackage(className)) {
            if (!RUNNING_ON_SYSTEM_CLASSPATH) {
                return false;
            }
            if (isSameOrAncestorLoader(AERO_CLASS_LOADER, loader)) {
                return true;
            }
            return isGradleWorkerPackage(className) && isGenuineGradleWorkerLoader(loader);
        }
        return false;
    }

    private static boolean isGradleWorkerPackage(String className) {
        return className.startsWith("org.gradle.") || className.startsWith("worker.org.gradle.");
    }

    private static boolean isGenuineGradleWorkerLoader(ClassLoader loader) {
        ClassLoader cur = loader;
        while (cur != null) {
            String name = cur.getClass().getName();
            if (name.startsWith("org.gradle.") || name.startsWith("worker.org.gradle.")) {
                return true;
            }
            cur = cur.getParent();
        }
        return false;
    }

    static boolean shouldSkipPlumbingFrame(String className) {
        if (className == null || className.isEmpty()) {
            return true;
        }
        return isAeroGuardOrServiceFrame(className)
                || isJdkPackage(className)
                || isPlatformRuntimePackage(className)
                || isTestRunnerPackage(className);
    }

    private static boolean isAeroServiceOriginFrame(String className) {
        if (className == null) {
            return false;
        }
        return className.equals("com.aelion.aero.bukkit.BukkitFleetService")
                || className.startsWith("com.aelion.aero.bukkit.BukkitFleetService$")
                || className.equals("com.aelion.aero.velocity.VelocityFleetService")
                || className.startsWith("com.aelion.aero.velocity.VelocityFleetService$")
                || className.equals("com.aelion.aero.bungee.BungeeFleetService")
                || className.startsWith("com.aelion.aero.bungee.BungeeFleetService$");
    }

    private static boolean isAeroGuardOrServiceFrame(String className) {
        return className.equals(ApiWhitelistGuard.class.getName())
                || className.startsWith(ApiWhitelistGuard.class.getName() + "$")
                || isAeroServiceOriginFrame(className)
                || className.equals("com.aelion.aero.bukkit.event.AeroFleetUpdateEvent")
                || className.equals("com.aelion.aero.bukkit.event.AeroDrainEvent");
    }

    private static boolean isJdkPackage(String className) {
        return className.startsWith("java.")
                || className.startsWith("javax.")
                || className.startsWith("jdk.")
                || className.startsWith("sun.")
                || className.startsWith("com.sun.");
    }

    private static boolean isPlatformRuntimePackage(String className) {
        return className.startsWith("org.bukkit.")
                || className.startsWith("io.papermc.")
                || className.startsWith("com.destroystokyo.paper.")
                || className.startsWith("net.minecraft.")
                || className.startsWith("com.mojang.")
                || className.startsWith("com.velocitypowered.")
                || className.startsWith("net.md_5.bungee.")
                || className.startsWith("io.netty.");
    }

    private static boolean isTestRunnerPackage(String className) {
        return className.startsWith("org.junit.")
                || className.startsWith("org.gradle.")
                || className.startsWith("worker.org.gradle.")
                || className.startsWith("com.intellij.rt.");
    }

    private static boolean isJdkClassLoader(ClassLoader loader) {
        return loader == null || (PLATFORM_CLASS_LOADER != null && loader == PLATFORM_CLASS_LOADER);
    }

    private static boolean isSameOrAncestorLoader(ClassLoader child, ClassLoader candidate) {
        if (candidate == null) {
            return true;
        }
        ClassLoader cur = child;
        while (cur != null) {
            if (cur == candidate) {
                return true;
            }
            cur = cur.getParent();
        }
        return false;
    }

    private static ClassLoader resolvePlatformClassLoader() {
        try {
            Method m = ClassLoader.class.getMethod("getPlatformClassLoader");
            return (ClassLoader) m.invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ClassLoader resolveSystemClassLoader() {
        try {
            return ClassLoader.getSystemClassLoader();
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean shouldSkipFrame(String className) {
        if (className == null || className.isEmpty()) {
            return true;
        }
        return isInternalAeroPackage(className) || shouldSkipPlumbingFrame(className);
    }

    private static String formatCaller(String pluginName, String className) {
        String p = pluginName == null || pluginName.trim().isEmpty() ? "<unknown-plugin>" : pluginName.trim();
        String c = className == null || className.trim().isEmpty() ? "<unknown-class>" : className.trim();
        return "plugin='" + p + "' class='" + c + "'";
    }

    static final class CallerFrame {
        final Class<?> callerClass;
        final String className;
        final boolean genuineInternalAero;

        CallerFrame(Class<?> callerClass, String className, boolean genuineInternalAero) {
            this.callerClass = callerClass;
            this.className = className;
            this.genuineInternalAero = genuineInternalAero;
        }
    }

    static final class CallerChain {
        static final CallerChain EMPTY = new CallerChain(Collections.<CallerFrame>emptyList(), false, false);

        final List<CallerFrame> callers;
        final boolean allVerifiedInternal;
        final boolean sawVerifiedInternalAero;

        CallerChain(List<CallerFrame> callers, boolean allVerifiedInternal, boolean sawVerifiedInternalAero) {
            this.callers = callers;
            this.allVerifiedInternal = allVerifiedInternal;
            this.sawVerifiedInternalAero = sawVerifiedInternalAero;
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

        @SuppressWarnings("unchecked")
        WalkResult collectCallers() {
            final AtomicBoolean failed = new AtomicBoolean(false);
            final AtomicBoolean sawInternalService = new AtomicBoolean(false);
            try {
                Function<java.util.stream.Stream<?>, List<Class<?>>> fn = stream -> stream
                        .map(frame -> {
                            try {
                                return (Class<?>) getDeclaringClassMethod.invoke(frame);
                            } catch (Throwable t) {
                                failed.set(true);
                                throw new IllegalStateException("StackFrame reflection failed", t);
                            }
                        })
                        .peek(cls -> {
                            if (cls != null
                                    && cls.getClassLoader() == AERO_CLASS_LOADER
                                    && isAeroServiceOriginFrame(cls.getName())) {
                                sawInternalService.set(true);
                            }
                        })
                        .filter(cls -> cls != null && !isTrustedPlumbingFrame(cls))
                        .collect(Collectors.<Class<?>>toList());
                List<Class<?>> found = (List<Class<?>>) walkMethod.invoke(walker, fn);
                if (failed.get() || found == null) {
                    return WalkResult.failed();
                }
                return WalkResult.ok(found, sawInternalService.get());
            } catch (Throwable ignored) {
                return WalkResult.failed();
            }
        }

        static final class WalkResult {
            final List<Class<?>> callers;
            final boolean failed;
            final boolean sawVerifiedInternalAero;

            private WalkResult(List<Class<?>> callers, boolean failed, boolean sawVerifiedInternalAero) {
                this.callers = callers;
                this.failed = failed;
                this.sawVerifiedInternalAero = sawVerifiedInternalAero;
            }

            static WalkResult ok(List<Class<?>> callers, boolean sawVerifiedInternalAero) {
                return new WalkResult(callers, false, sawVerifiedInternalAero);
            }

            static WalkResult failed() {
                return new WalkResult(Collections.<Class<?>>emptyList(), true, false);
            }
        }
    }
}
