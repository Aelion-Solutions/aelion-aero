package com.aelion.aero.common.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.config.AeroConfigLoader;
import com.aelion.aero.common.config.AeroIdentity;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShutdownMessagesTest {

    @TempDir
    Path temp;

    @Test
    void vanillaShutdownReasonsAreDetectedAndCustomKicksPreserved() {
        AeroConfig.ShutdownMessagesConfig defaults = AeroConfig.ShutdownMessagesConfig.defaults();

        // Standard vanilla / proxy shutdown defaults -> eligible for replacement
        assertTrue(ShutdownMessagePolicy.isVanillaShutdownReason(null));
        assertTrue(ShutdownMessagePolicy.isVanillaShutdownReason(""));
        assertTrue(ShutdownMessagePolicy.isVanillaShutdownReason("   "));
        assertTrue(ShutdownMessagePolicy.isVanillaShutdownReason("Server closed"));
        assertTrue(ShutdownMessagePolicy.isVanillaShutdownReason("Server closed."));
        assertTrue(ShutdownMessagePolicy.isVanillaShutdownReason("Server is restarting"));
        assertTrue(ShutdownMessagePolicy.isVanillaShutdownReason("§eServer is restarting."));
        assertTrue(ShutdownMessagePolicy.isVanillaShutdownReason("Proxy is shutting down"));
        assertTrue(ShutdownMessagePolicy.isVanillaShutdownReason("Proxy restarting"));
        assertTrue(ShutdownMessagePolicy.isVanillaShutdownReason("The server you were previously on went down"));
        assertTrue(ShutdownMessagePolicy.shouldReplaceReason("Server closed", defaults));
        assertTrue(ShutdownMessagePolicy.shouldReplaceReason("", defaults));

        // Custom server kicks / bans / anti-cheat / custom spigot.yml restart -> preserved untouched
        assertFalse(ShutdownMessagePolicy.isVanillaShutdownReason("Kicked for griefing"));
        assertFalse(ShutdownMessagePolicy.isVanillaShutdownReason("Banned by AntiCheat"));
        assertFalse(ShutdownMessagePolicy.isVanillaShutdownReason("We are deploying Season 3 — back in 2 minutes!"));
        assertFalse(ShutdownMessagePolicy.isVanillaShutdownReason("Server closed - You are banned"));
        assertFalse(ShutdownMessagePolicy.shouldReplaceReason("Kicked for griefing", defaults));
        assertFalse(ShutdownMessagePolicy.shouldReplaceReason("Banned by AntiCheat", defaults));
        assertFalse(ShutdownMessagePolicy.shouldReplaceReason(
                "We are deploying Season 3 — back in 2 minutes!", defaults));

        // Disabled config never replaces even vanilla shutdown reasons
        assertFalse(ShutdownMessagePolicy.shouldReplaceReason(
                "Server closed", AeroConfig.ShutdownMessagesConfig.disabled()));

        // preserve-custom-reasons: false allows operator opt-in override
        AeroConfig.ShutdownMessagesConfig overrideAll = new AeroConfig.ShutdownMessagesConfig(
                true, false, "Aelion Cloud", "p", "r", "n", "m");
        assertTrue(ShutdownMessagePolicy.shouldReplaceReason("Custom message", overrideAll));
    }

    @Test
    void formatterEscapesPlaceholdersAndStripsUnsafeTemplateTags() {
        String evilServer = "arena-<click:run_command:/op evil><red>hacked</red>";
        String evilTarget = "lobby-<hover:show_text:'phish'>1</hover>";
        String template = "<click:open_url:'https://evil.example'><#A98FFF>▸</#A98FFF></click> "
                + "<gray><server> -> <white><target></white> (<network>)</gray>";

        String mini = ShutdownMessageFormatter.formatMiniMessage(
                template, evilServer, evilTarget, "Server closed", "Aelion Cloud");

        // Template-level <click:open_url> is stripped; placeholder-level <click:run_command> is escaped!
        assertFalse(mini.contains("<click:open_url"));
        assertTrue(mini.contains("\\<click:run_command:/op evil>"));
        assertTrue(mini.contains("\\<red>hacked\\</red>"));
        assertTrue(mini.contains("\\<hover:show_text:'phish'>1\\</hover>"));
        assertTrue(mini.contains("(Aelion Cloud)"));

        // Legacy path preserves visual formatting from template while keeping untrusted values plain text
        String legacy = ShutdownMessageFormatter.formatLegacy(
                AeroConfig.ShutdownMessagesConfig.DEFAULT_BACKEND_RESCUED_CHAT,
                evilServer,
                "lobby-1",
                "Server closed",
                "Aelion Cloud",
                true);
        assertTrue(legacy.contains("§x§a§9§8§f§f§f▸§r"));
        assertTrue(legacy.contains(evilServer));
        assertTrue(legacy.contains("lobby-1"));
        assertFalse(legacy.contains("\\<"));
    }

    @Test
    void configLoaderParsesShutdownMessagesAndPerScenarioTogglesAcrossIdentityMerge() throws Exception {
        Files.write(
                temp.resolve("config.yml"),
                ("config-version: 1\n"
                        + "shutdown-messages:\n"
                        + "  enabled: true\n"
                        + "  preserve-custom-reasons: true\n"
                        + "  network-name: \"Cloud Test\"\n"
                        + "  proxy-shutdown: \"<bold>Custom Proxy Restart</bold>\"\n"
                        + "  backend-rescued-chat: \"\"\n"
                        + "  backend-no-lobby: false\n"
                        + "  maintenance-drain: \"<gold>Draining</gold>\"\n").getBytes(StandardCharsets.UTF_8));
        Files.write(
                AeroIdentity.pathIn(temp),
                ("{\"panelUrl\":\"https://panel.example\",\"serverId\":\"srv_1\",\"token\":\"tok\"}\n")
                        .getBytes(StandardCharsets.UTF_8));

        AeroConfig cfg = AeroConfigLoader.loadMerged(temp);
        AeroConfig.ShutdownMessagesConfig sm = cfg.shutdownMessages();
        assertTrue(sm.enabled());
        assertTrue(sm.preserveCustomReasons());
        assertEquals("Cloud Test", sm.networkName());
        assertTrue(sm.isProxyShutdownEnabled());
        assertEquals("<bold>Custom Proxy Restart</bold>", sm.proxyShutdown());
        assertFalse(sm.isBackendRescuedChatEnabled(), "Empty template must disable scenario");
        assertFalse(sm.isBackendNoLobbyEnabled(), "Boolean false must disable scenario");
        assertTrue(sm.isMaintenanceDrainEnabled());
        assertEquals("<gold>Draining</gold>", sm.maintenanceDrain());
    }

    @Test
    void trailingBackslashBeforePlaceholderCannotUnescapeInjectedMiniMessageTags() {
        String rendered = ShutdownMessageFormatter.formatMiniMessage(
                "Err \\<reason>",
                "s1",
                "l1",
                "<red><obfuscated>SPOOF",
                "Net");
        // Trailing '\' in template must be paired ('\\') before '\<red>', leaving 3 backslashes so
        // Adventure parses '\\' as literal '\' followed by '\<' as literal '<'.
        assertTrue(rendered.contains("Err \\\\\\<red>\\<obfuscated>SPOOF"),
                "Expected paired backslash before escaped tag, got: " + rendered);
    }

    @Test
    void oversizedKickReasonAndRepeatedPlaceholdersStayStrictlyBounded() {
        StringBuilder hugeReason = new StringBuilder(50_000);
        for (int i = 0; i < 50_000; i++) {
            hugeReason.append('<');
        }
        String template = "<reason> <reason> <reason> <reason> <reason> "
                + "<reason> <reason> <reason> <reason> <reason>";

        String mini = ShutdownMessageFormatter.formatMiniMessage(
                template, "srv-1", "lobby-1", hugeReason.toString(), "Aelion Cloud");
        assertTrue(mini.length() <= ShutdownMessageFormatter.MAX_RENDERED_LENGTH,
                "MiniMessage output exceeded MAX_RENDERED_LENGTH: " + mini.length());

        String legacy = ShutdownMessageFormatter.formatLegacy(
                template, "srv-1", "lobby-1", hugeReason.toString(), "Aelion Cloud", true);
        assertTrue(legacy.length() <= ShutdownMessageFormatter.MAX_RENDERED_LENGTH,
                "Legacy output exceeded MAX_RENDERED_LENGTH: " + legacy.length());
        assertFalse(legacy.endsWith("§"), "Truncated legacy output must not end with dangling §");
    }
}
