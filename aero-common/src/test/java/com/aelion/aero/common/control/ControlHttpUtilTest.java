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
}
