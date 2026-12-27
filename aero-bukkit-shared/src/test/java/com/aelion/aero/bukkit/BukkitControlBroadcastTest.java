package com.aelion.aero.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.ControlApi;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.control.ControlBroadcastResponse;
import com.aelion.aero.common.control.ControlHttpUtil;
import com.aelion.aero.common.json.AeroJson;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class BukkitControlBroadcastTest {

    @Test
    void loopbackPlayersAndBroadcastEndpointsEnforceAuthValidationAndDispatch() throws Exception {
        AtomicLong clock = new AtomicLong(1_735_500_000_000L);
        OnlineRoster roster = new OnlineRoster(clock::get, 50);
        UUID steveId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        roster.recordJoin(steveId, "Steve", 27L, 767);

        AtomicReference<ControlBroadcastRequest> lastBroadcast = new AtomicReference<ControlBroadcastRequest>();
        BukkitControlHttpServer server = new BukkitControlHttpServer(
                null,
                Logger.getLogger("test"),
                new AtomicReference<AeroConfig>(AeroConfig.empty()),
                () -> null,
                () -> null,
                roster,
                null,
                null,
                null,
                () -> true,
                req -> {
                    lastBroadcast.set(req);
                    return ControlBroadcastResponse.ok(req.isGlobal() ? 3 : 1, req.resolvedType(), !req.isGlobal());
                });

        // Bind strictly on 127.0.0.1 ephemeral port (zero Windows Firewall popups)
        int port;
        try (java.net.ServerSocket ss = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            port = ss.getLocalPort();
        }
        AeroConfig.ControlConfig cfg = new AeroConfig.ControlConfig(true, "127.0.0.1", port, "secret-token");
        server.start(cfg);
        try {
            String base = "http://127.0.0.1:" + port;

            // 1. GET /v1/players returns rich telemetry
            HttpResult playersRes = request("GET", base + ControlApi.PLAYERS_PATH, "secret-token", null);
            assertEquals(200, playersRes.status);
            JsonNode playersJson = AeroJson.mapper().readTree(playersRes.body);
            JsonNode p0 = playersJson.path("players").get(0);
            assertEquals("Steve", p0.path("name").asText());
            assertEquals(27L, p0.path("pingMs").asLong());
            assertEquals(767, p0.path("protocolVersion").asInt());
            assertEquals(1_735_500_000_000L, p0.path("connectedAtEpochMs").asLong());

            // 2. Unauthorized POST /v1/broadcast -> 401
            HttpResult unauth = request(
                    "POST",
                    base + ControlApi.BROADCAST_PATH,
                    "wrong-token",
                    "{\"type\":\"chat\",\"message\":\"hi\"}");
            assertEquals(401, unauth.status);

            // 3. Wrong method GET /v1/broadcast -> 405
            HttpResult wrongMethod = request("GET", base + ControlApi.BROADCAST_PATH, "secret-token", null);
            assertEquals(405, wrongMethod.status);

            // 4. Invalid broadcast type -> 400
            HttpResult badType = request(
                    "POST",
                    base + ControlApi.BROADCAST_PATH,
                    "secret-token",
                    "{\"type\":\"invalid\",\"message\":\"hi\"}");
            assertEquals(400, badType.status);

            // 5. Valid targeted title broadcast -> 200
            HttpResult ok = request(
                    "POST",
                    base + ControlApi.BROADCAST_PATH,
                    "secret-token",
                    "{\"type\":\"title\",\"message\":\"<gold>Event\",\"subtitle\":\"&eStarting\",\"targetPlayers\":[\"Steve\"]}");
            assertEquals(200, ok.status);
            JsonNode okJson = AeroJson.mapper().readTree(ok.body);
            assertTrue(okJson.path("ok").asBoolean());
            assertEquals(1, okJson.path("delivered").asInt());
            assertEquals("title", okJson.path("type").asText());
            assertTrue(okJson.path("targeted").asBoolean());
            assertEquals("<gold>Event", lastBroadcast.get().getMessage());
            assertEquals("&eStarting", lastBroadcast.get().getSubtitle());

            // 6. Global chat broadcast (omitted targetPlayers) -> 200
            HttpResult globalRes = request(
                    "POST",
                    base + ControlApi.BROADCAST_PATH,
                    "secret-token",
                    "{\"type\":\"chat\",\"message\":\"<green>Hello everyone!\"}");
            assertEquals(200, globalRes.status);
            JsonNode globalJson = AeroJson.mapper().readTree(globalRes.body);
            assertTrue(globalJson.path("ok").asBoolean());
            assertEquals(3, globalJson.path("delivered").asInt());
            assertEquals(false, globalJson.path("targeted").asBoolean());

            // 7. Browser Origin header -> 403 Forbidden (anti-CSRF / anti-DNS-rebinding)
            int badOriginStatus = rawHttpStatus(
                    port,
                    "GET " + ControlApi.PLAYERS_PATH + " HTTP/1.1\r\n"
                            + "Host: 127.0.0.1:" + port + "\r\n"
                            + "Origin: https://evil.example\r\n"
                            + ControlApi.TOKEN_HEADER + ": secret-token\r\n"
                            + "Connection: close\r\n\r\n");
            assertEquals(403, badOriginStatus);

            // 8. Non-loopback Host header -> 403 Forbidden (anti-DNS-rebinding)
            int badHostStatus = rawHttpStatus(
                    port,
                    "GET " + ControlApi.PLAYERS_PATH + " HTTP/1.1\r\n"
                            + "Host: evil.example:" + port + "\r\n"
                            + ControlApi.TOKEN_HEADER + ": secret-token\r\n"
                            + "Connection: close\r\n\r\n");
            assertEquals(403, badHostStatus);

            // 8b. Multi-header Origin (blank first + attacker second) -> 403 Forbidden
            int dupOriginStatus = rawHttpStatus(
                    port,
                    "GET " + ControlApi.PLAYERS_PATH + " HTTP/1.1\r\n"
                            + "Host: 127.0.0.1:" + port + "\r\n"
                            + "Origin: \r\n"
                            + "Origin: https://evil.example\r\n"
                            + ControlApi.TOKEN_HEADER + ": secret-token\r\n"
                            + "Connection: close\r\n\r\n");
            assertEquals(403, dupOriginStatus);

            // 8c. Duplicate Host headers -> rejected (400 by JDK HTTP parser or 403 by authorize())
            int dupHostStatus = rawHttpStatus(
                    port,
                    "GET " + ControlApi.PLAYERS_PATH + " HTTP/1.1\r\n"
                            + "Host: 127.0.0.1:" + port + "\r\n"
                            + "Host: evil.example\r\n"
                            + ControlApi.TOKEN_HEADER + ": secret-token\r\n"
                            + "Connection: close\r\n\r\n");
            assertTrue(dupHostStatus == 400 || dupHostStatus == 403,
                    "Duplicate Host headers must be rejected with 400 or 403, got: " + dupHostStatus);

            // 9. Non-exact subpath on prefix context -> 404 Not Found
            HttpResult subpath = request("GET", base + ControlApi.HEALTH_PATH + "/extra", "secret-token", null);
            assertEquals(404, subpath.status);

            // 10. Oversized >1 MiB Content-Length rejected early -> 413 Payload Too Large
            int tooLargeStatus = rawHttpStatus(
                    port,
                    "POST " + ControlApi.BROADCAST_PATH + " HTTP/1.1\r\n"
                            + "Host: 127.0.0.1:" + port + "\r\n"
                            + ControlApi.TOKEN_HEADER + ": secret-token\r\n"
                            + "Content-Type: application/json\r\n"
                            + "Content-Length: " + (ControlHttpUtil.MAX_BODY_BYTES + 128) + "\r\n"
                            + "Connection: close\r\n\r\n");
            assertEquals(413, tooLargeStatus);
        } finally {
            server.stop();
        }
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static int rawHttpStatus(int port, String rawRequest) throws Exception {
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            OutputStream out = socket.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String statusLine = reader.readLine();
            assertTrue(statusLine != null && statusLine.startsWith("HTTP/1."),
                    "Expected HTTP status line, got: " + statusLine);
            String[] parts = statusLine.split(" ");
            return Integer.parseInt(parts[1]);
        }
    }

    private static HttpResult request(String method, String url, String token, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        if (token != null) {
            conn.setRequestProperty(ControlApi.TOKEN_HEADER, token);
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
        }
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String respBody = "";
        if (in != null) {
            try (InputStream stream = in) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[1024];
                int n;
                while ((n = stream.read(chunk)) != -1) {
                    buf.write(chunk, 0, n);
                }
                respBody = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        conn.disconnect();
        return new HttpResult(status, respBody);
    }
}
