package com.aelion.aero.common.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.json.AeroJson;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ControlPlayersResponseTest {

    @Test
    void emptySerializesPlayersArray() throws Exception {
        String json = AeroJson.mapper().writeValueAsString(ControlPlayersResponse.empty());
        JsonNode node = AeroJson.mapper().readTree(json);
        assertTrue(node.path("players").isArray());
        assertEquals(0, node.path("players").size());
    }

    @Test
    void entriesSerializeUuidNameAndRichTelemetry() throws Exception {
        ControlPlayersResponse body = ControlPlayersResponse.of(Collections.singletonList(
                new ControlPlayerEntry(
                        "11111111-1111-1111-1111-111111111111",
                        "Steve",
                        42L,
                        767,
                        1_735_000_000_000L)));
        String json = AeroJson.mapper().writeValueAsString(body);
        JsonNode node = AeroJson.mapper().readTree(json);
        assertEquals(1, node.path("players").size());
        JsonNode p = node.path("players").get(0);
        assertEquals("11111111-1111-1111-1111-111111111111", p.path("uuid").asText());
        assertEquals("Steve", p.path("name").asText());
        assertEquals(42L, p.path("pingMs").asLong());
        assertEquals(767, p.path("protocolVersion").asInt());
        assertEquals(1_735_000_000_000L, p.path("connectedAtEpochMs").asLong());
    }

    @Test
    void legacyTwoFieldPayloadDeserializesWithSafeDefaults() throws Exception {
        String legacyJson = "{\"players\":[{\"uuid\":\"11111111-1111-1111-1111-111111111111\",\"name\":\"Alex\"}]}";
        ControlPlayersResponse parsed = AeroJson.mapper().readValue(legacyJson, ControlPlayersResponse.class);
        assertEquals(1, parsed.getPlayers().size());
        ControlPlayerEntry entry = parsed.getPlayers().get(0);
        assertEquals("Alex", entry.getName());
        assertEquals(-1L, entry.getPingMs());
        assertEquals(-1, entry.getProtocolVersion());
        assertEquals(0L, entry.getConnectedAtEpochMs());
    }

    @Test
    void sessionTrackerRecordsConnectAndCleansUpOnDisconnectAndPrune() {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        PlayerSessionTracker tracker = new PlayerSessionTracker(clock::get);

        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        UUID u3 = UUID.randomUUID();

        assertEquals(1_700_000_000_000L, tracker.onConnect(u1));
        clock.addAndGet(5_000L);
        assertEquals(1_700_000_005_000L, tracker.ensureConnected(u2));
        // ensureConnected preserves existing timestamp
        clock.addAndGet(10_000L);
        assertEquals(1_700_000_000_000L, tracker.ensureConnected(u1));
        assertEquals(2, tracker.size());

        // Disconnect removes immediately (zero leak)
        tracker.onDisconnect(u1);
        assertEquals(0L, tracker.connectedAt(u1));
        assertEquals(1, tracker.size());

        // Defensive prune removes stale UUIDs not in online set
        tracker.onConnect(u3);
        assertEquals(2, tracker.size());
        tracker.pruneExcept(Arrays.asList(u2));
        assertEquals(1, tracker.size());
        assertEquals(0L, tracker.connectedAt(u3));
        assertEquals(1_700_000_005_000L, tracker.connectedAt(u2));

        tracker.clear();
        assertEquals(0, tracker.size());
    }
}
