package com.aelion.aero.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.api.SelfStatusRequest;
import com.aelion.aero.common.control.ControlHealthResponse;
import com.aelion.aero.common.json.AeroJson;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReadinessGateConfigTest {

    @TempDir
    Path temp;

    @Test
    void defaultsAreSafeAndDisabled() {
        ReadinessGateConfig cfg = ReadinessGateConfig.defaults();
        assertFalse(cfg.enabled());
        assertTrue(cfg.requiredPlugins().isEmpty());
        assertTrue(cfg.requireSignals().isEmpty());
        assertEquals(60, cfg.timeoutSeconds());
        assertEquals(ReadinessGateConfig.ActionOnFailure.SHUTDOWN, cfg.actionOnFailure());
        assertTrue(cfg.blockLoginsUntilReady());
        assertEquals(
                "<red>This server is still starting up. Please try again in a moment.",
                cfg.unreadyKickMessage());
        assertEquals(
                "<red>This server failed startup checks and is unavailable.",
                cfg.failedKickMessage());
    }

    @Test
    void requiredModulesTurnTheGateOn() {
        ReadinessGateConfig off = new ReadinessGateConfig(
                false,
                Arrays.asList("Vault"),
                Arrays.asList("arena"),
                45,
                ReadinessGateConfig.ActionOnFailure.BLOCK,
                true,
                "wait",
                "failed");
        assertSame(off, off.withRequiredModules(new ArrayList<>()));

        ReadinessGateConfig gate = off.withRequiredModules(Arrays.asList("module:party"));
        assertTrue(gate.enabled());
        assertEquals(Arrays.asList("module:party"), gate.requiredPlugins());
        assertTrue(gate.requireSignals().isEmpty());
        assertEquals(45, gate.timeoutSeconds());
        assertEquals(ReadinessGateConfig.ActionOnFailure.BLOCK, gate.actionOnFailure());
    }

    @Test
    void requiredModulesJoinAGateThatIsOn() {
        List<String> plugins = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            plugins.add("plugin" + i);
        }
        ReadinessGateConfig on = new ReadinessGateConfig(
                true,
                plugins,
                Arrays.asList("arena"),
                45,
                ReadinessGateConfig.ActionOnFailure.BLOCK,
                true,
                "wait",
                "failed");

        ReadinessGateConfig gate = on.withRequiredModules(Arrays.asList("module:party"));

        // Neither the module nor a plugin that was required before may fall off the end of the list.
        assertEquals(on.requiredPlugins().size() + 1, gate.requiredPlugins().size());
        assertTrue(gate.requiredPlugins().contains("module:party"));
        assertTrue(gate.requiredPlugins().containsAll(on.requiredPlugins()));
        assertEquals(Arrays.asList("arena"), gate.requireSignals());
    }

    @Test
    void parsesStandaloneConfigYaml() throws Exception {
        Files.write(
                temp.resolve("config.yml"),
                ("config-version: 1\n"
                        + "readiness-gate:\n"
                        + "  enabled: true\n"
                        + "  required-plugins:\n"
                        + "    - LuckPerms\n"
                        + "    - Vault\n"
                        + "  require-signals:\n"
                        + "    - arena-loaded\n"
                        + "  timeout-seconds: 90\n"
                        + "  action-on-failure: block\n"
                        + "  block-logins-until-ready: false\n"
                        + "  unready-kick-message: \"<yellow>Warming up...\"\n"
                        + "  failed-kick-message: \"<red>Startup failed.\"\n").getBytes(StandardCharsets.UTF_8));

        AeroConfig cfg = AeroConfigLoader.loadMerged(temp);
        ReadinessGateConfig rg = cfg.readinessGate();
        assertTrue(rg.enabled());
        assertEquals(Arrays.asList("LuckPerms", "Vault"), rg.requiredPlugins());
        assertEquals(Arrays.asList("arena-loaded"), rg.requireSignals());
        assertEquals(90, rg.timeoutSeconds());
        assertEquals(ReadinessGateConfig.ActionOnFailure.BLOCK, rg.actionOnFailure());
        assertFalse(rg.blockLoginsUntilReady());
        assertEquals("<yellow>Warming up...", rg.unreadyKickMessage());
        assertEquals("<red>Startup failed.", rg.failedKickMessage());
    }

    @Test
    void mergesPanelSidecarAeroAeAndDotAelionAeroAeWithLocalOverrides() throws Exception {
        // Default operator config.yml without readiness-gate inherits Panel sidecar automatically.
        Files.write(
                temp.resolve("config.yml"),
                "config-version: 1\n".getBytes(StandardCharsets.UTF_8));
        Files.write(
                AeroIdentity.pathIn(temp),
                ("{\n"
                        + "  \"panelUrl\": \"https://panel.example\",\n"
                        + "  \"serverId\": \"srv-1\",\n"
                        + "  \"token\": \"tok-1\",\n"
                        + "  \"readinessGate\": {\n"
                        + "    \"enabled\": true,\n"
                        + "    \"requiredPlugins\": [\"Vault\", \"LuckPerms\"],\n"
                        + "    \"requireSignals\": [\"worlds-ready\"],\n"
                        + "    \"timeoutSeconds\": 45,\n"
                        + "    \"actionOnFailure\": \"shutdown\"\n"
                        + "  }\n"
                        + "}\n").getBytes(StandardCharsets.UTF_8));

        AeroConfig fromAeroAe = AeroConfigLoader.loadMerged(temp);
        assertEquals("https://panel.example", fromAeroAe.panelUrl());
        assertTrue(fromAeroAe.readinessGate().enabled());
        assertEquals(Arrays.asList("Vault", "LuckPerms"), fromAeroAe.readinessGate().requiredPlugins());
        assertEquals(Arrays.asList("worlds-ready"), fromAeroAe.readinessGate().requireSignals());
        assertEquals(45, fromAeroAe.readinessGate().timeoutSeconds());
        assertEquals(ReadinessGateConfig.ActionOnFailure.SHUTDOWN, fromAeroAe.readinessGate().actionOnFailure());

        // YAML .aelion-aero.ae sidecar overlays aero.ae readinessGate without wiping identity fields.
        Files.write(
                AeroIdentity.sidecarPathIn(temp),
                ("readiness-gate:\n"
                        + "  action-on-failure: block\n"
                        + "  timeout-seconds: 120\n").getBytes(StandardCharsets.UTF_8));

        AeroConfig withSidecar = AeroConfigLoader.loadMerged(temp);
        assertEquals("https://panel.example", withSidecar.panelUrl());
        assertEquals("srv-1", withSidecar.serverId());
        assertTrue(withSidecar.readinessGate().enabled());
        assertEquals(Arrays.asList("Vault", "LuckPerms"), withSidecar.readinessGate().requiredPlugins());
        assertEquals(120, withSidecar.readinessGate().timeoutSeconds());
        assertEquals(ReadinessGateConfig.ActionOnFailure.BLOCK, withSidecar.readinessGate().actionOnFailure());

        // Local config.yml explicitly overriding a single field wins over sidecar while preserving other fields.
        Files.write(
                temp.resolve("config.yml"),
                ("config-version: 1\n"
                        + "readiness-gate:\n"
                        + "  timeout-seconds: 30\n").getBytes(StandardCharsets.UTF_8));

        AeroConfig withLocalOverride = AeroConfigLoader.loadMerged(temp);
        assertTrue(withLocalOverride.readinessGate().enabled());
        assertEquals(Arrays.asList("Vault", "LuckPerms"), withLocalOverride.readinessGate().requiredPlugins());
        assertEquals(30, withLocalOverride.readinessGate().timeoutSeconds());
        assertEquals(ReadinessGateConfig.ActionOnFailure.BLOCK, withLocalOverride.readinessGate().actionOnFailure());
    }

    @Test
    void clampsBoundsSanitizesNamesAndRejectsUnsafeKickTagsAndInvalidAction() {
        List<String> tooManyPlugins = new ArrayList<String>();
        tooManyPlugins.add("  ");
        tooManyPlugins.add("Vault\u0000\n\r");
        tooManyPlugins.add("vault"); // case-insensitive duplicate
        StringBuilder overlong = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            overlong.append('X');
        }
        tooManyPlugins.add(overlong.toString());
        for (int i = 0; i < 80; i++) {
            tooManyPlugins.add("Plugin-" + i);
        }

        Map<String, Object> raw = new LinkedHashMap<String, Object>();
        raw.put("enabled", Boolean.TRUE);
        raw.put("requiredPlugins", tooManyPlugins);
        raw.put("requireSignals", tooManyPlugins);
        raw.put("timeoutSeconds", Integer.valueOf(1));
        raw.put("actionOnFailure", "explode-server");
        raw.put("unreadyKickMessage", "<click:run_command:/op>Bad</click><red>Starting");
        raw.put("failedKickMessage", "   ");

        ReadinessGateConfig low = ReadinessGateConfig.fromMap(raw);
        assertEquals(ReadinessGateConfig.MIN_TIMEOUT_SECONDS, low.timeoutSeconds());
        assertEquals(ReadinessGateConfig.ActionOnFailure.SHUTDOWN, low.actionOnFailure());
        assertEquals(ReadinessGateConfig.MAX_REQUIRED_PLUGINS, low.requiredPlugins().size());
        assertEquals(ReadinessGateConfig.MAX_REQUIRED_SIGNALS, low.requireSignals().size());
        assertEquals("Vault", low.requiredPlugins().get(0));
        assertEquals(ReadinessGateConfig.MAX_NAME_LENGTH, low.requiredPlugins().get(1).length());
        assertFalse(low.unreadyKickMessage().contains("click:"));
        assertTrue(low.unreadyKickMessage().contains("<red>Starting"));
        assertEquals(ReadinessGateConfig.DEFAULT_FAILED_KICK_MESSAGE, low.failedKickMessage());

        raw.put("timeoutSeconds", Integer.valueOf(9999));
        ReadinessGateConfig high = ReadinessGateConfig.fromMap(raw);
        assertEquals(ReadinessGateConfig.MAX_TIMEOUT_SECONDS, high.timeoutSeconds());
    }

    @Test
    void serializesReadinessFieldsInSelfStatusAndControlHealth() throws Exception {
        SelfStatusRequest status = new SelfStatusRequest("Lobby", 0, 50);
        status.setLocalJoinable(Boolean.FALSE);
        status.setJoinable(Boolean.FALSE);
        status.setReadinessState("FAILED");
        status.setReadinessReason("Required plugin not enabled: Vault");
        String statusJson = AeroJson.mapper().writeValueAsString(status);
        assertTrue(statusJson.contains("\"readinessState\":\"FAILED\""));
        assertTrue(statusJson.contains("\"readinessReason\":\"Required plugin not enabled: Vault\""));

        ControlHealthResponse health = ControlHealthResponse.starting()
                .withReadiness("PENDING", "Waiting for readiness signals: worlds")
                .withLocalJoinable(Boolean.FALSE);
        String healthJson = AeroJson.mapper().writeValueAsString(health);
        ControlHealthResponse decoded = AeroJson.mapper().readValue(healthJson, ControlHealthResponse.class);
        assertFalse(decoded.isOk());
        assertEquals(Boolean.FALSE, decoded.getReady());
        assertEquals("PENDING", decoded.getReadinessState());
        assertEquals("Waiting for readiness signals: worlds", decoded.getReadinessReason());

        ControlHealthResponse ready = ControlHealthResponse.ok().withReadiness("READY", "");
        String readyJson = AeroJson.mapper().writeValueAsString(ready);
        assertTrue(readyJson.contains("\"readinessState\":\"READY\""));
        assertFalse(readyJson.contains("readinessReason"));
        assertNull(ready.getReadinessReason());
    }
}
