package com.aelion.aero.common.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.json.AeroJson;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ControlBroadcastTest {

    @Test
    void requestJsonParsesAllFieldsAndDefaults() throws Exception {
        String fullJson = "{"
                + "\"type\":\"title\","
                + "\"message\":\"<gold>Maintenance\","
                + "\"subtitle\":\"<yellow>Starting in 30s\","
                + "\"fadeInMs\":400,"
                + "\"stayMs\":3000,"
                + "\"fadeOutMs\":600,"
                + "\"targetPlayers\":[\"Steve\",\"11111111-1111-1111-1111-111111111111\"]"
                + "}";
        ControlBroadcastRequest req = AeroJson.mapper().readValue(fullJson, ControlBroadcastRequest.class);
        assertNull(req.validate());
        assertEquals(ControlBroadcastRequest.Type.TITLE, req.resolvedType());
        assertEquals("<gold>Maintenance", req.getMessage());
        assertEquals("<yellow>Starting in 30s", req.getSubtitle());
        assertEquals(400, req.effectiveFadeInMs());
        assertEquals(3000, req.effectiveStayMs());
        assertEquals(600, req.effectiveFadeOutMs());
        assertFalse(req.isGlobal());
        assertEquals(2, req.getTargetPlayers().size());

        // Minimal payload uses defaults
        ControlBroadcastRequest minimal = AeroJson.mapper().readValue(
                "{\"message\":\"Hello fleet\"}", ControlBroadcastRequest.class);
        assertNull(minimal.validate());
        assertEquals(ControlBroadcastRequest.Type.CHAT, minimal.resolvedType());
        assertEquals(ControlBroadcastRequest.DEFAULT_FADE_IN_MS, minimal.effectiveFadeInMs());
        assertEquals(ControlBroadcastRequest.DEFAULT_STAY_MS, minimal.effectiveStayMs());
        assertEquals(ControlBroadcastRequest.DEFAULT_FADE_OUT_MS, minimal.effectiveFadeOutMs());
        assertTrue(minimal.isGlobal());
    }

    @Test
    void requestValidationRejectsInvalidTypeAndEmptyBodies() {
        ControlBroadcastRequest badType = new ControlBroadcastRequest();
        badType.setType("bossbar");
        badType.setMessage("hi");
        assertNotNull(badType.validate());

        ControlBroadcastRequest emptyChat = ControlBroadcastRequest.chat("   ");
        assertNotNull(emptyChat.validate());

        ControlBroadcastRequest emptyActionbar = ControlBroadcastRequest.actionBar("");
        assertNotNull(emptyActionbar.validate());

        ControlBroadcastRequest emptyTitle = ControlBroadcastRequest.title(" ", "");
        assertNotNull(emptyTitle.validate());

        // Subtitle-only title is valid
        ControlBroadcastRequest subtitleOnly = ControlBroadcastRequest.title("", "<yellow>Sub");
        assertNull(subtitleOnly.validate());
    }

    @Test
    void targetMatchingSupportsGlobalUuidAndCaseInsensitiveNames() {
        UUID steveId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID alexId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        UUID notchId = UUID.fromString("33333333-3333-3333-3333-333333333333");

        ControlBroadcastRequest global = ControlBroadcastRequest.chat("Hello all");
        assertTrue(global.isGlobal());
        assertTrue(global.matchesTarget(steveId, "Steve"));
        assertTrue(global.matchesTarget(alexId, "Alex"));

        ControlBroadcastRequest targeted = ControlBroadcastRequest.actionBar("Heads up!");
        targeted.setTargetPlayers(Arrays.asList("STEVE", alexId.toString().toUpperCase()));
        assertFalse(targeted.isGlobal());
        assertTrue(targeted.matchesTarget(steveId, "steve"));
        assertTrue(targeted.matchesTarget(alexId, "RandomAlias"));
        assertFalse(targeted.matchesTarget(notchId, "Notch"));
    }

    @Test
    void miniMessageConversionSupportsLegacyCodesHexAndPreservesExistingTags() {
        assertEquals(
                "<green><bold>Hello <aqua>World",
                BroadcastText.toMiniMessage("&a&lHello §bWorld"));
        assertEquals(
                "<#ff5500>Orange <gradient:red:blue>Grad</gradient>",
                BroadcastText.toMiniMessage("&#ff5500Orange <gradient:red:blue>Grad</gradient>"));
        assertEquals(
                "<#12ab34>Hex",
                BroadcastText.toMiniMessage("§x§1§2§a§b§3§4Hex"));
        // Literal ampersands untouched
        assertEquals(
                "Tom & Jerry <gold>Win!",
                BroadcastText.toMiniMessage("Tom & Jerry <gold>Win!"));
    }

    @Test
    void legacyFallbackConvertsMiniMessageAndStripsUnsupportedTags() {
        assertEquals(
                "§6§lAlert§r: §eRestarting",
                BroadcastText.toLegacySection("<gold><bold>Alert</bold>: &eRestarting", true));
        // Hex with supportsHex=true emits Bungee §x format
        assertEquals(
                "§x§f§f§0§0§a§aPink",
                BroadcastText.toLegacySection("<#ff00aa>Pink", true));
        // Hex with supportsHex=false approximates to nearest legacy color (no raw §x leak)
        String legacy18 = BroadcastText.toLegacySection("<#ff5555>Red", false);
        assertEquals("§cRed", legacy18);
        // Gradient falls back to first stop and strips closing/click tags cleanly
        assertEquals(
                "§cHi§r",
                BroadcastText.toLegacySection("<click:run_command:/hub><gradient:red:blue>Hi</gradient></click>", false));
    }

    @Test
    void responseSerializesDeliveredTypeAndTargeted() throws Exception {
        ControlBroadcastResponse resp = ControlBroadcastResponse.ok(
                5, ControlBroadcastRequest.Type.ACTIONBAR, true);
        String json = AeroJson.mapper().writeValueAsString(resp);
        JsonNode node = AeroJson.mapper().readTree(json);
        assertTrue(node.path("ok").asBoolean());
        assertEquals(5, node.path("delivered").asInt());
        assertEquals("actionbar", node.path("type").asText());
        assertTrue(node.path("targeted").asBoolean());
    }
}
