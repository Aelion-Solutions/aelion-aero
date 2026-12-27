package com.aelion.aero.common.fleet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.api.SelfStatusRequest;
import com.aelion.aero.common.control.ControlHealthResponse;
import com.aelion.aero.common.json.AeroJson;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class LocalServerStateAndStatusJsonTest {

    @Test
    void normalizesBoundsAndClearsCustomState() {
        assertEquals("LOBBY", LocalServerState.normalizeState("lobby"));
        assertEquals("IN_GAME", LocalServerState.normalizeState("  in   game  "));
        assertEquals("MAINTENANCE", LocalServerState.normalizeState("Maintenance"));
        assertEquals("STAGE-2.1", LocalServerState.normalizeState("stage-2.1!@#"));
        assertNull(LocalServerState.normalizeState(null));
        assertNull(LocalServerState.normalizeState("   "));
        assertNull(LocalServerState.normalizeState("!!!"));

        String overLong = "abcdefghijklmnopqrstuvwxyz0123456789extra";
        String bounded = LocalServerState.normalizeState(overLong);
        assertEquals(LocalServerState.MAX_STATE_LENGTH, bounded.length());
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ012345", bounded);
    }

    @Test
    void changeListenerFiresOnlyOnEffectiveTransitions() {
        AtomicInteger changes = new AtomicInteger();
        LocalServerState state = new LocalServerState(changes::incrementAndGet);

        assertTrue(state.setLocalState("ingame"));
        assertEquals("INGAME", state.customState());
        assertEquals(1, changes.get());

        // Same normalized value should not re-trigger.
        assertFalse(state.setLocalState("  INGAME "));
        assertEquals(1, changes.get());

        assertTrue(state.setLocalJoinable(false));
        assertEquals(Boolean.FALSE, state.localJoinable());
        assertEquals(2, changes.get());

        assertFalse(state.setLocalJoinable(false));
        assertEquals(2, changes.get());

        assertTrue(state.clearLocalJoinable());
        assertNull(state.localJoinable());
        assertEquals(3, changes.get());

        assertFalse(state.clearLocalJoinable());
        assertEquals(3, changes.get());

        assertTrue(state.clearLocalState());
        assertNull(state.customState());
        assertEquals(4, changes.get());
    }

    @Test
    void effectiveJoinableHonorsDrainOverrideAndCapacity() {
        LocalServerState state = new LocalServerState();

        // Automatic capacity check when localJoinable is null.
        assertTrue(state.effectiveJoinable(false, 5, 20));
        assertFalse(state.effectiveJoinable(false, 20, 20));
        assertFalse(state.effectiveJoinable(true, 0, 20));

        // Explicit false overrides spare capacity.
        state.setLocalJoinable(false);
        assertFalse(state.effectiveJoinable(false, 0, 20));

        // Explicit true allows soft-full override unless draining.
        state.setLocalJoinable(true);
        assertTrue(state.effectiveJoinable(false, 20, 20));
        assertFalse(state.effectiveJoinable(true, 0, 20));
    }

    @Test
    void selfStatusRequestAndControlStatusSerializeCustomStateAndLocalJoinable() throws Exception {
        SelfStatusRequest req = new SelfStatusRequest("Arena #1", 8, 16);
        req.setDraining(Boolean.FALSE);
        req.setJoinable(Boolean.FALSE);
        req.setLocalJoinable(Boolean.FALSE);
        req.setCustomState("INGAME");

        String json = AeroJson.mapper().writeValueAsString(req);
        assertTrue(json.contains("\"customState\":\"INGAME\""));
        assertTrue(json.contains("\"localJoinable\":false"));

        SelfStatusRequest minimal = new SelfStatusRequest("Lobby", 1, 50);
        String minimalJson = AeroJson.mapper().writeValueAsString(minimal);
        assertFalse(minimalJson.contains("customState"));
        assertFalse(minimalJson.contains("localJoinable"));

        ControlHealthResponse status = ControlHealthResponse.ok()
                .withDraining(false)
                .withCustomState("STARTING")
                .withLocalJoinable(Boolean.TRUE);
        String statusJson = AeroJson.mapper().writeValueAsString(status);
        assertTrue(statusJson.contains("\"customState\":\"STARTING\""));
        assertTrue(statusJson.contains("\"localJoinable\":true"));
        ControlHealthResponse decoded = AeroJson.mapper().readValue(statusJson, ControlHealthResponse.class);
        assertEquals("STARTING", decoded.getCustomState());
        assertEquals(Boolean.TRUE, decoded.getLocalJoinable());
    }

    @Test
    void updateGameStateAtomicallyUpdatesSanitizesAndSerializesMetadata() throws Exception {
        AtomicInteger changes = new AtomicInteger();
        LocalServerState state = new LocalServerState(changes::incrementAndGet);

        assertTrue(state.updateGameState("in game", false, "  bedwars-4v4  ", "§aAncient\nTemple\t(v2)"));
        assertEquals("IN_GAME", state.customState());
        assertEquals(Boolean.FALSE, state.localJoinable());
        assertEquals("bedwars-4v4", state.gameGroup());
        assertEquals("Ancient Temple (v2)", state.mapName());
        assertEquals(1, changes.get(), "Atomic updateGameState must fire listener only once");

        // Identical normalized values should not re-trigger.
        assertFalse(state.updateGameState("IN_GAME", false, "bedwars-4v4", "Ancient   Temple (v2)"));
        assertEquals(1, changes.get());

        // Overlong metadata is bounded to MAX_METADATA_LENGTH.
        StringBuilder longMap = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            longMap.append('m');
        }
        assertTrue(state.updateGameState("lobby", true, "   ", longMap.toString()));
        assertEquals("LOBBY", state.customState());
        assertEquals(Boolean.TRUE, state.localJoinable());
        assertNull(state.gameGroup());
        assertEquals(LocalServerState.MAX_METADATA_LENGTH, state.mapName().length());
        assertEquals(2, changes.get());

        SelfStatusRequest req = new SelfStatusRequest("Arena #1", 8, 16);
        req.setCustomState(state.customState());
        req.setLocalJoinable(state.localJoinable());
        req.setGameGroup("skywars-solo");
        req.setMapName("Sky Island");
        String json = AeroJson.mapper().writeValueAsString(req);
        assertTrue(json.contains("\"gameGroup\":\"skywars-solo\""));
        assertTrue(json.contains("\"mapName\":\"Sky Island\""));
    }

    @Test
    void normalizeMetadataStripsTrailingSectionSignAndMiniMessageDelimiters() {
        assertEquals("Desert", LocalServerState.normalizeMetadata("Desert§", 64));
        assertEquals("Map", LocalServerState.normalizeMetadata("§§cMap§", 64));
        assertNull(LocalServerState.normalizeMetadata("§", 64));
        String noTags = LocalServerState.normalizeMetadata("<click:run_command:/op>Arena</click>", 64);
        assertFalse(noTags.contains("<"));
        assertFalse(noTags.contains(">"));
    }
}
