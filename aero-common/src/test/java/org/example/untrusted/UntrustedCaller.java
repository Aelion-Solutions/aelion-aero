package org.example.untrusted;

import com.aelion.aero.common.security.ApiWhitelistGuard;

/**
 * Helper class intentionally outside {@code com.aelion.aero.*} so tests can verify real
 * {@link java.lang.StackWalker} caller resolution under Java 21/25 JPMS encapsulation.
 */
public final class UntrustedCaller {

    private UntrustedCaller() {
    }

    public static void invokeCheckAccess(ApiWhitelistGuard guard, String methodName, boolean readOnly) {
        guard.checkAccess(methodName, readOnly);
    }
}
