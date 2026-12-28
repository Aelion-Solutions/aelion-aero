package com.aelion.aero.common.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.AeroVersion;
import com.aelion.aero.common.api.PanelApiException;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.SelfStatusRequest;
import com.aelion.aero.common.json.AeroJson;
import com.fasterxml.jackson.databind.JsonNode;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ProxyModuleReporterTest {

    private final BlockingQueue<SelfStatusRequest> sent = new LinkedBlockingQueue<SelfStatusRequest>();
    private boolean panelFails;

    @Test
    void sendsTheStateOfEveryModule() throws Exception {
        ModuleReport report = ModuleReport.of(Arrays.asList(
                new ModuleStatus("party", "1.2.0", ModuleState.LOADED, null),
                new ModuleStatus("signs", "1.0.0", ModuleState.HASH_MISMATCH, "file was changed")), null);
        AeroIo io = new AeroIo((message, error) -> { });
        ProxyModuleReporter reporter = new ProxyModuleReporter(() -> report, this::panel);
        try {
            reporter.start(io);

            SelfStatusRequest request = sent.poll(5, TimeUnit.SECONDS);
            JsonNode json = AeroJson.mapper().valueToTree(request);
            assertEquals(AeroVersion.running(), json.path("aeroVersion").asText());
            assertEquals(1, json.path("moduleApi").asInt());
            assertEquals("party", json.at("/modules/0/id").asText());
            assertEquals("1.2.0", json.at("/modules/0/version").asText());
            assertEquals("loaded", json.at("/modules/0/state").asText());
            assertFalse(json.at("/modules/0").hasNonNull("reason"));
            assertEquals("hash_mismatch", json.at("/modules/1/state").asText());
            assertEquals("file was changed", json.at("/modules/1/reason").asText());
            assertFalse(json.hasNonNull("modulesError"));
        } finally {
            reporter.stop();
            io.close();
        }
    }

    @Test
    void saysNothingWithoutAModuleList() throws Exception {
        AeroIo io = new AeroIo((message, error) -> { });
        ProxyModuleReporter reporter = new ProxyModuleReporter(ModuleReport::off, this::panel);
        try {
            reporter.start(io);
            assertNull(sent.poll(300, TimeUnit.MILLISECONDS));
        } finally {
            reporter.stop();
            io.close();
        }
    }

    @Test
    void backendStatusStaysTheSameWithoutAModuleList() throws Exception {
        SelfStatusRequest request = new SelfStatusRequest("Lobby", 0, 50);
        String before = AeroJson.mapper().writeValueAsString(request);
        request.setModuleReport(ModuleReport.off());
        assertEquals(before, AeroJson.mapper().writeValueAsString(request));
        assertFalse(before.contains("odule"));
        assertFalse(before.contains("aeroVersion"));

        request.setModuleReport(ModuleReport.of(Collections.<ModuleStatus>emptyList(), "not valid JSON"));
        JsonNode json = AeroJson.mapper().valueToTree(request);
        assertTrue(json.path("modules").isArray());
        assertEquals("not valid JSON", json.path("modulesError").asText());
    }

    @Test
    void aPanelErrorDoesNotEndTheReports() {
        ProxyModuleReporter reporter = new ProxyModuleReporter(
                () -> ModuleReport.of(Collections.<ModuleStatus>emptyList(), null), this::panel);
        panelFails = true;
        reporter.push();
        panelFails = false;
        reporter.push();
        assertEquals(2, sent.size());
    }

    private PanelClient panel() {
        return (PanelClient) Proxy.newProxyInstance(
                PanelClient.class.getClassLoader(),
                new Class<?>[] {PanelClient.class},
                (proxy, method, args) -> {
                    if ("postSelfStatus".equals(method.getName())) {
                        sent.add((SelfStatusRequest) args[0]);
                        if (panelFails) {
                            throw new PanelApiException(503, "down");
                        }
                    }
                    return null;
                });
    }
}
