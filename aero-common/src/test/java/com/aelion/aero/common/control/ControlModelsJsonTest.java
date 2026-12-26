package com.aelion.aero.common.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.api.SelfStatusRequest;
import com.aelion.aero.common.json.AeroJson;
import org.junit.jupiter.api.Test;

class ControlModelsJsonTest {

    @Test
    void healthResponseSerializesTelemetryAndDraining() throws Exception {
        ControlHealthResponse health = ControlHealthResponse.ok()
                .withDraining(true)
                .withPlayers(12, 100)
                .withTps(19.95, 19.90, 19.85, 14.25)
                .withHeap(512L, 2048L);
        String json = AeroJson.mapper().writeValueAsString(health);
        ControlHealthResponse decoded = AeroJson.mapper().readValue(json, ControlHealthResponse.class);
        assertTrue(decoded.isOk());
        assertEquals(Boolean.TRUE, decoded.getReady());
        assertEquals(Boolean.TRUE, decoded.getDraining());
        assertNotNull(decoded.getTps());
        assertEquals(3, decoded.getTps().length);
        assertEquals(19.95, decoded.getTps()[0], 0.001);
        assertEquals(14.25, decoded.getMspt(), 0.001);
        assertEquals(12, decoded.getOnlinePlayers());
        assertEquals(512L, decoded.getHeapUsedMb());
    }

    @Test
    void drainRequestAndResponseRoundTrip() throws Exception {
        String raw = "{\"countdownSeconds\":15,\"targetGroup\":\"lobbies\",\"broadcastTitle\":true,\"shutdownAfterDrain\":true}";
        ControlDrainRequest req = AeroJson.mapper().readValue(raw, ControlDrainRequest.class);
        assertFalse(req.isCancel());
        assertEquals(15, req.countdownSecondsOrDefault(10));
        assertEquals("lobbies", req.getTargetGroup());
        assertTrue(req.shouldBroadcastTitle());
        assertTrue(req.shouldShutdownAfterDrain());

        ControlDrainResponse resp = ControlDrainResponse.of(true, 4, 15, "game-1", "drain started");
        String json = AeroJson.mapper().writeValueAsString(resp);
        ControlDrainResponse decoded = AeroJson.mapper().readValue(json, ControlDrainResponse.class);
        assertTrue(decoded.isDraining());
        assertEquals(4, decoded.getRemainingPlayers());
        assertEquals("game-1", decoded.getServer());
    }

    @Test
    void selfStatusRequestIncludesTpsMsptAndDraining() throws Exception {
        SelfStatusRequest req = new SelfStatusRequest("Lobby", 5, 50);
        req.setTps(new double[] {20.0, 19.8, 19.7});
        req.setMspt(11.5);
        req.setDraining(Boolean.TRUE);
        req.setJoinable(Boolean.FALSE);
        String json = AeroJson.mapper().writeValueAsString(req);
        assertTrue(json.contains("\"tps\""));
        assertTrue(json.contains("\"mspt\":11.5"));
        assertTrue(json.contains("\"draining\":true"));
        assertTrue(json.contains("\"joinable\":false"));
    }
}
