package com.aelion.aero.common.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.aelion.aero.common.config.AeroConfig;
import org.junit.jupiter.api.Test;

class PanelHttpTest {

    @Test
    void panelClientsShareTheSameOkHttpClientAndDisableRedirects() {
        PanelHttp http = new PanelHttp(false);
        try {
            AeroConfig config = AeroConfig.empty();
            HttpPanelClient first = http.panelClient(config);
            HttpPanelClient second = http.panelClient(config);
            assertSame(http.client(), first.httpClient());
            assertSame(first.httpClient(), second.httpClient());
            assertFalse(http.client().followRedirects());
            assertFalse(http.client().followSslRedirects());
        } finally {
            http.close();
        }
    }

    @Test
    void panelPathsEncodesServerIdAndRejectsTraversal() {
        assertEquals("/api/aero/v1/servers/srv-123_a.b", PanelPaths.server("srv-123_a.b"));
        assertEquals("/api/aero/v1/servers/..%2Fadmin%3Fx%3D1", PanelPaths.server("../admin?x=1"));
        assertThrows(IllegalArgumentException.class, () -> PanelPaths.server(""));
        assertThrows(IllegalArgumentException.class, () -> PanelPaths.server(".."));
        assertThrows(IllegalArgumentException.class, () -> PanelPaths.server("."));
    }

    @Test
    void sanitizeEtagDropsMalformedOrNonAsciiValues() {
        assertEquals("\"srv-v1\"", HttpPanelClient.sanitizeEtag("\"srv-v1\""));
        assertEquals("W/\"abc-123\"", HttpPanelClient.sanitizeEtag("  W/\"abc-123\"  "));
        assertNull(HttpPanelClient.sanitizeEtag(null));
        assertNull(HttpPanelClient.sanitizeEtag("   "));
        assertNull(HttpPanelClient.sanitizeEtag("\"bad\r\nHeader: evil\""));
        assertNull(HttpPanelClient.sanitizeEtag("\"non-ascii-\u00E9\""));
        StringBuilder oversized = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            oversized.append('a');
        }
        assertNull(HttpPanelClient.sanitizeEtag(oversized.toString()));
    }
}
