package com.aelion.aero.common.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.fleet.FleetSnapshotCache;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class HttpPanelClientEtagTest {

    @Test
    void conditionalPollingSendsIfNoneMatchAndHandles304WithoutReparsing() throws Exception {
        AtomicReference<String> serverEtag = new AtomicReference<String>("\"srv-v1\"");
        AtomicReference<String> groupEtag = new AtomicReference<String>("\"grp-v1\"");
        AtomicReference<String> serversBody = new AtomicReference<String>(
                "[{\"id\":\"s1\",\"name\":\"lobby-1\",\"proxyName\":\"lobby-1\",\"joinable\":true,\"draining\":false}]");
        AtomicReference<String> groupsBody = new AtomicReference<String>(
                "[{\"id\":\"g1\",\"name\":\"Lobbies\",\"members\":[{\"id\":\"s1\",\"name\":\"lobby-1\",\"joinable\":true}]}]");
        AtomicInteger server304Count = new AtomicInteger();
        AtomicInteger group304Count = new AtomicInteger();

        // Bind strictly to 127.0.0.1 ephemeral port so Windows Firewall never prompts.
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext(PanelPaths.SERVERS, exchange -> {
            String inm = exchange.getRequestHeaders().getFirst("If-None-Match");
            String etag = serverEtag.get();
            exchange.getResponseHeaders().set("ETag", etag);
            if (etag.equals(inm)) {
                server304Count.incrementAndGet();
                exchange.sendResponseHeaders(304, -1);
                exchange.close();
                return;
            }
            byte[] bytes = serversBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        http.createContext(PanelPaths.GROUPS, exchange -> {
            String inm = exchange.getRequestHeaders().getFirst("If-None-Match");
            String etag = groupEtag.get();
            exchange.getResponseHeaders().set("ETag", etag);
            if (etag.equals(inm)) {
                group304Count.incrementAndGet();
                exchange.sendResponseHeaders(304, -1);
                exchange.close();
                return;
            }
            byte[] bytes = groupsBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        http.start();

        PanelHttp panelHttp = new PanelHttp(false);
        try {
            int port = http.getAddress().getPort();
            AeroConfig cfg = new AeroConfig(
                    "http://127.0.0.1:" + port,
                    "srv-local",
                    "test-token",
                    AeroConfig.ControlConfig.disabled());
            FleetSnapshotCache cache = new FleetSnapshotCache(
                    () -> cfg,
                    panelHttp::panelClient,
                    (m, t) -> {});

            // 1. Initial poll: 200 OK with ETag "v1"
            cache.refresh();
            assertEquals(1, cache.listServers().size());
            assertTrue(cache.listServers().get(0).joinable());
            assertEquals(1, cache.listGroups().size());
            assertEquals(0, server304Count.get());
            assertEquals(0, group304Count.get());

            // 2. Second poll: sends If-None-Match -> 304 Not Modified, retains cached snapshot
            cache.refresh();
            assertEquals(1, server304Count.get());
            assertEquals(1, group304Count.get());
            assertEquals(1, cache.listServers().size());
            assertEquals("s1", cache.listServers().get(0).id());

            // 3. Panel updates ETag + marks server draining -> 200 OK updates snapshot
            serverEtag.set("\"srv-v2\"");
            serversBody.set(
                    "[{\"id\":\"s1\",\"name\":\"lobby-1\",\"proxyName\":\"lobby-1\",\"joinable\":true,\"draining\":true}]");
            cache.refresh();
            assertEquals(1, server304Count.get());
            assertEquals(2, group304Count.get());
            assertFalse(cache.listServers().get(0).joinable());
            assertTrue(panelHttp.lastRttMillis() >= 0L);
            assertEquals(6L, cache.totalConditionalRequests());
            assertEquals(3L, cache.etagNotModifiedCount());
            assertEquals(0.5, cache.etagHitRatio(), 0.001);
        } finally {
            panelHttp.close();
            http.stop(0);
        }
    }
}
