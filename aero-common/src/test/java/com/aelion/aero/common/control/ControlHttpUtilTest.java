package com.aelion.aero.common.control;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.json.AeroJson;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import org.junit.jupiter.api.Test;

class ControlHttpUtilTest {

    @Test
    void constantTimeEqualsValidatesTokens() {
        assertTrue(ControlHttpUtil.constantTimeEquals("secret-token-123", "secret-token-123"));
        assertFalse(ControlHttpUtil.constantTimeEquals("secret-token-123", "secret-token-124"));
        assertFalse(ControlHttpUtil.constantTimeEquals("short", "much-longer-token"));
        assertFalse(ControlHttpUtil.constantTimeEquals(null, "token"));
        assertFalse(ControlHttpUtil.constantTimeEquals("token", null));
    }

    @Test
    void readBodyBoundedEnforcesLimit() throws Exception {
        byte[] okBytes = "hello world".getBytes(StandardCharsets.UTF_8);
        byte[] read = ControlHttpUtil.readBodyBounded(new ByteArrayInputStream(okBytes), okBytes.length);
        assertArrayEquals(okBytes, read);

        byte[] tooBig = new byte[128];
        assertThrows(ControlHttpUtil.PayloadTooLargeException.class,
                () -> ControlHttpUtil.readBodyBounded(new ByteArrayInputStream(tooBig), 64));
    }

    @Test
    @SuppressWarnings("unchecked")
    void errorJsonEscapesSpecialCharacters() throws Exception {
        String raw = "backend not registered: \"bad\\name\"\nline2";
        String json = ControlHttpUtil.errorJson(raw);
        Map<String, String> parsed = AeroJson.mapper().readValue(json, Map.class);
        assertEquals(raw, parsed.get("error"));
    }

    @Test
    void newControlExecutorIsBoundedAndShutdownable() {
        ExecutorService exec = ControlHttpUtil.newControlExecutor();
        try {
            assertTrue(exec instanceof ThreadPoolExecutor);
            ThreadPoolExecutor pool = (ThreadPoolExecutor) exec;
            assertTrue(pool.getMaximumPoolSize() <= 16);
        } finally {
            exec.shutdownNow();
        }
        assertTrue(exec.isShutdown());
    }

    @Test
    void hostOriginPathContentLengthAndLoopbackBindValidation() throws Exception {
        // Host header validation
        assertTrue(ControlHttpUtil.isValidLoopbackHostHeader("127.0.0.1:25580", 25580));
        assertTrue(ControlHttpUtil.isValidLoopbackHostHeader("localhost:25580", 25580));
        assertTrue(ControlHttpUtil.isValidLoopbackHostHeader("[::1]:25580", 25580));
        assertTrue(ControlHttpUtil.isValidLoopbackHostHeader("127.0.0.1", 25580));
        assertFalse(ControlHttpUtil.isValidLoopbackHostHeader("127.0.0.1:9999", 25580));
        assertFalse(ControlHttpUtil.isValidLoopbackHostHeader("evil.example:25580", 25580));
        assertFalse(ControlHttpUtil.isValidLoopbackHostHeader("192.168.1.10:25580", 25580));
        assertFalse(ControlHttpUtil.isValidLoopbackHostHeader("", 25580));
        assertFalse(ControlHttpUtil.isValidLoopbackHostHeader(null, 25580));

        // Origin header detection
        assertTrue(ControlHttpUtil.hasOriginHeader("https://evil.example"));
        assertFalse(ControlHttpUtil.hasOriginHeader(null));
        assertFalse(ControlHttpUtil.hasOriginHeader("   "));

        // Exact path matching
        assertTrue(ControlHttpUtil.matchesExactPath("/v1/health", "/v1/health"));
        assertFalse(ControlHttpUtil.matchesExactPath("/v1/health/extra", "/v1/health"));
        assertFalse(ControlHttpUtil.matchesExactPath("/v1/players/other", "/v1/players"));

        // Early Content-Length check
        ControlHttpUtil.checkContentLength("512", 1024);
        assertThrows(ControlHttpUtil.PayloadTooLargeException.class,
                () -> ControlHttpUtil.checkContentLength(String.valueOf(ControlHttpUtil.MAX_BODY_BYTES + 1),
                        ControlHttpUtil.MAX_BODY_BYTES));
        assertThrows(IllegalArgumentException.class,
                () -> ControlHttpUtil.checkContentLength("-1", 1024));
        assertThrows(IllegalArgumentException.class,
                () -> ControlHttpUtil.checkContentLength("abc", 1024));

        // Loopback bind resolution
        com.aelion.aero.common.config.AeroConfig.ControlConfig okCfg =
                new com.aelion.aero.common.config.AeroConfig.ControlConfig(true, "127.0.0.1", 25580, "token-123");
        assertTrue(ControlHttpUtil.resolveLoopbackBindAddress(okCfg).getAddress().isLoopbackAddress());

        com.aelion.aero.common.config.AeroConfig.ControlConfig nonLoopback =
                new com.aelion.aero.common.config.AeroConfig.ControlConfig(true, "0.0.0.0", 25580, "token-123");
        assertThrows(java.io.IOException.class, () -> ControlHttpUtil.resolveLoopbackBindAddress(nonLoopback));

        com.aelion.aero.common.config.AeroConfig.ControlConfig emptyToken =
                new com.aelion.aero.common.config.AeroConfig.ControlConfig(true, "127.0.0.1", 25580, "");
        assertThrows(java.io.IOException.class, () -> ControlHttpUtil.resolveLoopbackBindAddress(emptyToken));
    }
}
