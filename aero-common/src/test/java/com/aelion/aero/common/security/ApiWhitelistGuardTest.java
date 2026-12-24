package com.aelion.aero.common.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.config.AeroConfig.ApiWhitelistConfig;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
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
}
