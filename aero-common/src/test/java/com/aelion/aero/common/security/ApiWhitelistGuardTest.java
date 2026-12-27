package com.aelion.aero.common.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.config.AeroConfig.ApiWhitelistConfig;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ApiWhitelistGuardTest {

    @Test
    void disabledWhitelistAllowsEveryone() {
        ApiWhitelistConfig cfg = ApiWhitelistConfig.disabled();
        ApiWhitelistGuard guard = new ApiWhitelistGuard(() -> cfg, c -> "EvilPlugin", (m, t) -> {});
        assertDoesNotThrow(() -> guard.checkCaller("kickPlayer", false, "com.evil.Exploit", "EvilPlugin"));
    }

    @Test
    void enforceModeBlocksUnlistedPluginsAndAllowsMatchingPluginOrPackage() {
        ApiWhitelistConfig cfg = new ApiWhitelistConfig(
                true,
                ApiWhitelistConfig.Mode.ENFORCE,
                false,
                Arrays.asList("AelionSigns", "AelionNPCs"),
                Collections.singletonList("com.aelion.trusted")
        );
        List<String> warnings = new ArrayList<String>();
        ApiWhitelistGuard guard = new ApiWhitelistGuard(() -> cfg, c -> null, (m, t) -> warnings.add(m));

        // Case-insensitive plugin allowlist match
        assertDoesNotThrow(() -> guard.checkCaller("transferToGroup", false, "org.example.Signs", "aelionsigns"));
        // Package prefix match (boundary-safe)
        assertDoesNotThrow(() -> guard.checkCaller("listServers", true, "com.aelion.trusted.Bridge", "OtherPlugin"));
        // Internal Aero bypass
        assertDoesNotThrow(() -> guard.checkCaller("kickPlayer", false, "com.aelion.aero.bukkit.AeroCommand", "AelionAero"));
        // Prefix boundary check: com.aelion.trustedevil must NOT match com.aelion.trusted
        assertThrows(SecurityException.class,
                () -> guard.checkCaller("kickPlayer", false, "com.aelion.trustedevil.Exploit", "Evil"));
        // Unknown caller fails closed in enforce mode
        assertThrows(SecurityException.class,
                () -> guard.checkCaller("refresh", false, null, null));
        assertEquals(2, warnings.size());
    }

    @Test
    void warnModeLogsWithoutThrowingAndAllowReadSkipsReads() {
        ApiWhitelistConfig warnCfg = new ApiWhitelistConfig(
                true,
                ApiWhitelistConfig.Mode.WARN,
                true,
                Collections.singletonList("AelionSigns"),
                Collections.<String>emptyList()
        );
        List<String> warnings = new ArrayList<String>();
        ApiWhitelistGuard guard = new ApiWhitelistGuard(() -> warnCfg, c -> null, (m, t) -> warnings.add(m));

        assertDoesNotThrow(() -> guard.checkCaller("listServers", true, "com.evil.Spy", "SpyPlugin"));
        assertTrue(warnings.isEmpty());

        assertDoesNotThrow(() -> guard.checkCaller("kickPlayer", false, "com.evil.Spy", "SpyPlugin"));
        assertEquals(1, warnings.size());
        // Rate-limited repeat warning for same caller+method
        assertDoesNotThrow(() -> guard.checkCaller("kickPlayer", false, "com.evil.Spy", "SpyPlugin"));
        assertEquals(1, warnings.size());
    }

    @Test
    void frameSkipLogicRecognizesExternalPluginFrames() {
        assertTrue(ApiWhitelistGuard.shouldSkipFrame("com.aelion.aero.bukkit.BukkitFleetService"));
        assertTrue(ApiWhitelistGuard.shouldSkipFrame("java.lang.reflect.Method"));
        assertTrue(ApiWhitelistGuard.shouldSkipFrame("org.bukkit.plugin.SimplePluginManager"));
        assertFalse(ApiWhitelistGuard.shouldSkipFrame("com.example.thirdparty.SneakyPlugin"));
    }

    @Test
    void stackWalkerEnforcesUnauthorizedExternalCallerOnModernJvm() {
        ApiWhitelistConfig enforceCfg = new ApiWhitelistConfig(
                true,
                ApiWhitelistConfig.Mode.ENFORCE,
                false,
                Collections.singletonList("AelionSigns"),
                Collections.singletonList("com.aelion.trusted")
        );
        List<String> warnings = new ArrayList<String>();
        ApiWhitelistGuard guard = new ApiWhitelistGuard(
                () -> enforceCfg,
                cls -> "UntrustedPlugin",
                (m, t) -> warnings.add(m)
        );

        // Unauthorized caller outside com.aelion.aero.* MUST throw SecurityException on Java 21/25!
        assertThrows(SecurityException.class,
                () -> org.example.untrusted.UntrustedCaller.invokeCheckAccess(guard, "kickPlayer", false));
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("org.example.untrusted.UntrustedCaller"));
        assertTrue(warnings.get(0).contains("UntrustedPlugin"));

        // Internal com.aelion.aero.* call succeeds.
        assertDoesNotThrow(() -> guard.checkAccess("kickPlayer", false));
    }

    @Test
    void stackWalkerAllowsWhitelistedExternalPackageOrPlugin() {
        ApiWhitelistConfig pkgAllowed = new ApiWhitelistConfig(
                true,
                ApiWhitelistConfig.Mode.ENFORCE,
                false,
                Collections.<String>emptyList(),
                Collections.singletonList("org.example.untrusted")
        );
        ApiWhitelistGuard pkgGuard = new ApiWhitelistGuard(() -> pkgAllowed, cls -> "Unknown", (m, t) -> {});
        assertDoesNotThrow(
                () -> org.example.untrusted.UntrustedCaller.invokeCheckAccess(pkgGuard, "transferToGroup", false));

        ApiWhitelistConfig pluginAllowed = new ApiWhitelistConfig(
                true,
                ApiWhitelistConfig.Mode.ENFORCE,
                false,
                Collections.singletonList("AelionSigns"),
                Collections.<String>emptyList()
        );
        ApiWhitelistGuard pluginGuard =
                new ApiWhitelistGuard(() -> pluginAllowed, cls -> "AelionSigns", (m, t) -> {});
        assertDoesNotThrow(
                () -> org.example.untrusted.UntrustedCaller.invokeCheckAccess(pluginGuard, "transferToGroup", false));
    }

    @Test
    void warningCacheRemainsBounded() {
        ApiWhitelistConfig warnCfg = new ApiWhitelistConfig(
                true,
                ApiWhitelistConfig.Mode.WARN,
                false,
                Collections.<String>emptyList(),
                Collections.<String>emptyList()
        );
        List<String> warnings = new ArrayList<String>();
        ApiWhitelistGuard guard = new ApiWhitelistGuard(() -> warnCfg, cls -> null, (m, t) -> warnings.add(m));
        for (int i = 0; i < 1200; i++) {
            guard.checkCaller("kickPlayer", false, "com.evil.Caller" + i, "Evil" + i);
        }
        assertEquals(1200, warnings.size());
    }

    @Test
    void spoofedInternalPackageFromUntrustedClassLoaderIsRejected() throws Exception {
        ApiWhitelistConfig enforceCfg = new ApiWhitelistConfig(
                true,
                ApiWhitelistConfig.Mode.ENFORCE,
                false,
                Collections.singletonList("AelionSigns"),
                Collections.<String>emptyList()
        );
        ApiWhitelistGuard guard = new ApiWhitelistGuard(() -> enforceCfg, cls -> "EvilPlugin", (m, t) -> {});

        // String-only checkCaller must reject com.aelion.aero.* when pluginName is not AelionAero.
        assertThrows(SecurityException.class,
                () -> guard.checkCaller("kickPlayer", false, "com.aelion.aero.Spoof", "EvilPlugin"));

        // Define a genuine class named com.aelion.aero.common.security.SpoofInvoker in a child ClassLoader
        // (different ClassLoader from ApiWhitelistGuard!) and verify BOTH checkCallerClass and live StackWalker reject it.
        ClassLoader spoofLoader = new ChildDefiningClassLoader(ApiWhitelistGuard.class.getClassLoader());
        Class<?> spoofClass = spoofLoader.loadClass(SpoofInvoker.class.getName());
        assertFalse(ApiWhitelistGuard.isGenuineInternalAeroClass(spoofClass));
        assertThrows(SecurityException.class,
                () -> guard.checkCallerClass("kickPlayer", false, spoofClass));

        Runnable invoker = (Runnable) spoofClass
                .getConstructor(ApiWhitelistGuard.class)
                .newInstance(guard);
        assertThrows(SecurityException.class, invoker::run);
    }

    @Test
    void plumbingOnlyStackFailsClosedInEnforceMode() throws Throwable {
        ApiWhitelistConfig enforceCfg = new ApiWhitelistConfig(
                true,
                ApiWhitelistConfig.Mode.ENFORCE,
                false,
                Collections.singletonList("AelionSigns"),
                Collections.<String>emptyList()
        );
        ApiWhitelistGuard guard = new ApiWhitelistGuard(() -> enforceCfg, cls -> null, (m, t) -> {});

        // Bind guard.checkAccess("kickPlayer", false) into a JDK-generated proxy Runnable and run on a fresh Thread
        // so ONLY java.*/jdk.* plumbing frames exist on the stack.
        MethodHandle target = MethodHandles.lookup().findVirtual(
                ApiWhitelistGuard.class,
                "checkAccess",
                MethodType.methodType(void.class, String.class, boolean.class));
        MethodHandle bound = MethodHandles.insertArguments(target, 0, guard, "kickPlayer", Boolean.FALSE);
        Runnable jdkProxy = MethodHandleProxies.asInterfaceInstance(Runnable.class, bound);

        AtomicReference<Throwable> thrown = new AtomicReference<Throwable>();
        Thread t = new Thread(() -> {
            try {
                jdkProxy.run();
            } catch (Throwable err) {
                thrown.set(err);
            }
        });
        // Wait: lambda above adds ApiWhitelistGuardTest frame; pass jdkProxy directly to Thread!
        Thread purePlumbingThread = new Thread(jdkProxy, "pure-plumbing-test");
        purePlumbingThread.setUncaughtExceptionHandler((thread, err) -> thrown.set(err));
        purePlumbingThread.start();
        purePlumbingThread.join(5_000L);
        assertTrue(thrown.get() instanceof SecurityException,
                "Expected SecurityException on plumbing-only stack, got: " + thrown.get());

        // Internal caller check must also fail closed on a plumbing-only stack without an Aero service frame.
        MethodHandle internalTarget = MethodHandles.lookup().findStatic(
                ApiWhitelistGuard.class,
                "requireInternalAeroCaller",
                MethodType.methodType(void.class, String.class));
        MethodHandle internalBound = MethodHandles.insertArguments(
                internalTarget, 0, "AeroFleetUpdateEvent.<init>");
        Runnable internalProxy = MethodHandleProxies.asInterfaceInstance(Runnable.class, internalBound);
        AtomicReference<Throwable> internalThrown = new AtomicReference<Throwable>();
        Thread internalPlumbingThread = new Thread(internalProxy, "pure-plumbing-internal-test");
        internalPlumbingThread.setUncaughtExceptionHandler((thread, err) -> internalThrown.set(err));
        internalPlumbingThread.start();
        internalPlumbingThread.join(5_000L);
        assertTrue(internalThrown.get() instanceof SecurityException,
                "Expected SecurityException from requireInternalAeroCaller on plumbing-only stack, got: "
                        + internalThrown.get());
    }

    @Test
    void confusedDeputyThroughWhitelistedHelperIsBlocked() {
        ApiWhitelistConfig enforceCfg = new ApiWhitelistConfig(
                true,
                ApiWhitelistConfig.Mode.ENFORCE,
                false,
                Collections.<String>emptyList(),
                Collections.singletonList("org.example.whitelisted")
        );
        ApiWhitelistGuard guard = new ApiWhitelistGuard(() -> enforceCfg, cls -> "SomePlugin", (m, t) -> {});

        // Direct call from whitelisted helper (under internal test) succeeds.
        assertDoesNotThrow(
                () -> org.example.whitelisted.WhitelistedHelper.forwardCheckAccess(guard, "kickPlayer", false));

        // Call from untrusted caller THROUGH whitelisted helper MUST fail closed!
        assertThrows(SecurityException.class,
                () -> org.example.untrusted.UntrustedCaller.invokeThroughWhitelistedHelper(
                        guard, "kickPlayer", false));
    }

    public static final class SpoofInvoker implements Runnable {
        private final ApiWhitelistGuard guard;

        public SpoofInvoker(ApiWhitelistGuard guard) {
            this.guard = guard;
        }

        @Override
        public void run() {
            guard.checkAccess("kickPlayer", false);
        }
    }

    /**
     * Child-first ClassLoader that reloads {@link SpoofInvoker} in an isolated ClassLoader
     * while delegating all other classes (including {@link ApiWhitelistGuard}) to the parent.
     */
    private static final class ChildDefiningClassLoader extends ClassLoader {
        ChildDefiningClassLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (SpoofInvoker.class.getName().equals(name)) {
                String res = name.replace('.', '/') + ".class";
                try (InputStream in = getParent().getResourceAsStream(res)) {
                    if (in == null) {
                        throw new ClassNotFoundException(name);
                    }
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                    }
                    byte[] bytes = out.toByteArray();
                    Class<?> defined = defineClass(name, bytes, 0, bytes.length);
                    if (resolve) {
                        resolveClass(defined);
                    }
                    return defined;
                } catch (Exception e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
            return super.loadClass(name, resolve);
        }
    }
}
