package org.example.whitelisted;

import com.aelion.aero.common.security.ApiWhitelistGuard;

/**
 * Simulates a whitelisted shared library invoking {@link ApiWhitelistGuard#checkAccess}
 * on behalf of an untrusted caller further down the stack (confused-deputy regression test).
 */
public final class WhitelistedHelper {

    private WhitelistedHelper() {
    }

    public static void forwardCheckAccess(ApiWhitelistGuard guard, String methodName, boolean readOnly) {
        guard.checkAccess(methodName, readOnly);
    }
}
