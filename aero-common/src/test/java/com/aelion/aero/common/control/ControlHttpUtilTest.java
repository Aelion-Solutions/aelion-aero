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

    @Test
    void multiHeaderOriginAndHostValidationRejectsDuplicatesAndBlanks() {
        // Blank first Origin followed by attacker Origin must be rejected
        assertTrue(ControlHttpUtil.hasAnyOriginHeader(java.util.Arrays.asList("", "https://evil.example")));
        assertTrue(ControlHttpUtil.hasAnyOriginHeader(java.util.Collections.singletonList("")));
        assertFalse(ControlHttpUtil.hasAnyOriginHeader(null));
        assertFalse(ControlHttpUtil.hasAnyOriginHeader(java.util.Collections.<String>emptyList()));

        // Duplicate Host headers must be rejected even if first is loopback
        assertTrue(ControlHttpUtil.isValidSingleLoopbackHostHeader(
                java.util.Collections.singletonList("127.0.0.1:25580"), 25580));
        assertFalse(ControlHttpUtil.isValidSingleLoopbackHostHeader(
                java.util.Arrays.asList("127.0.0.1:25580", "evil.example"), 25580));
        assertFalse(ControlHttpUtil.isValidSingleLoopbackHostHeader(
                java.util.Collections.<String>emptyList(), 25580));
        assertFalse(ControlHttpUtil.isValidSingleLoopbackHostHeader(null, 25580));
    }

    @Test
    void controlExecutorSaturationDoesNotThrowRejectedExecutionException() throws Exception {
        java.util.List<String> warnings = new java.util.concurrent.CopyOnWriteArrayList<String>();
        ExecutorService exec = ControlHttpUtil.newControlExecutor(warnings::add);
        java.util.concurrent.CountDownLatch blockWorkers = new java.util.concurrent.CountDownLatch(1);
        try {
            // Saturate 8 workers + 64 queue slots + 48 overflow tasks -> must NEVER throw
            for (int i = 0; i < 120; i++) {
                exec.execute(() -> {
                    try {
                        blockWorkers.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertFalse(warnings.isEmpty(), "Expected rate-limited saturation warning");
        } finally {
            blockWorkers.countDown();
            exec.shutdownNow();
        }
    }

    @Test
    void parseBackendAddressAvoidsBlockingDnsAndValidatesHostSyntax() {
        java.net.InetSocketAddress ipv4 = ControlHttpUtil.parseBackendAddress("127.0.0.1:25565");
        assertTrue(ipv4 != null && !ipv4.isUnresolved() && ipv4.getPort() == 25565);

        java.net.InetSocketAddress ipv6 = ControlHttpUtil.parseBackendAddress("[::1]:25566");
        assertTrue(ipv6 != null && !ipv6.isUnresolved() && ipv6.getPort() == 25566);

        // 50 unresolvable hostnames must parse instantaneously as unresolved without OS DNS calls
        long startNs = System.nanoTime();
        for (int i = 0; i < 50; i++) {
            java.net.InetSocketAddress unresolved =
                    ControlHttpUtil.parseBackendAddress("nonexistent-" + i + ".invalid:25565");
            assertTrue(unresolved != null && unresolved.isUnresolved());
            assertEquals("nonexistent-" + i + ".invalid", unresolved.getHostString());
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertTrue(elapsedMs < 1_000L, "parseBackendAddress must never block on OS DNS, took " + elapsedMs + "ms");

        // Malformed hostnames & invalid IPv4/IPv6 rejected
        assertTrue(ControlHttpUtil.parseBackendAddress("999.999.999.999:25565") == null);
        assertTrue(ControlHttpUtil.parseBackendAddress("-bad.host:25565") == null);
        assertTrue(ControlHttpUtil.parseBackendAddress("a..b:25565") == null);
        assertTrue(ControlHttpUtil.parseBackendAddress("[not-ipv6]:25565") == null);
        assertTrue(ControlHttpUtil.parseBackendAddress("127.0.0.1:0") == null);
        assertTrue(ControlHttpUtil.parseBackendAddress("127.0.0.1:70000") == null);
    }
}
