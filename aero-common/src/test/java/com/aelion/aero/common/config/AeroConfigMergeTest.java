package com.aelion.aero.common.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AeroConfigMergeTest {

    @TempDir
    Path temp;

    @Test
    void identityOverlaysOperatorYaml() throws Exception {
        Files.write(
                temp.resolve("config.yml"),
                "config-version: 1\n".getBytes(StandardCharsets.UTF_8));
        Files.write(
                AeroIdentity.pathIn(temp),
                ("{\n"
                        + "  \"panelUrl\": \"https://panel.local\",\n"
                        + "  \"serverId\": \"srv_1\",\n"
                        + "  \"token\": \"secret\",\n"
                        + "  \"panelInsecureSsl\": true,\n"
                        + "  \"control\": {\n"
                        + "    \"enabled\": true,\n"
                        + "    \"bind\": \"127.0.0.1\",\n"
                        + "    \"port\": 25581,\n"
                        + "    \"token\": \"ctrl\"\n"
                        + "  }\n"
                        + "}\n").getBytes(StandardCharsets.UTF_8));

        AeroConfig cfg = AeroConfigLoader.loadMerged(temp);
        assertEquals("https://panel.local", cfg.panelUrl());
        assertEquals("srv_1", cfg.serverId());
        assertEquals("secret", cfg.token());
        assertTrue(cfg.panelInsecureSsl());
        assertTrue(cfg.control().enabled());
        assertEquals(25581, cfg.control().port());
        assertEquals("ctrl", cfg.control().token());
    }

    @Test
    void legacyYamlIdentityUsedWhenAeroAeMissing() throws Exception {
        Files.write(
                temp.resolve("config.yml"),
                ("panel-url: \"https://old.example\"\n"
                        + "server-id: \"legacy\"\n"
                        + "token: \"tok\"\n"
                        + "panel-insecure-ssl: true\n"
                        + "control:\n"
                        + "  enabled: true\n"
                        + "  bind: \"127.0.0.1\"\n"
                        + "  port: 25580\n"
                        + "  token: \"c\"\n").getBytes(StandardCharsets.UTF_8));

        AeroConfig cfg = AeroConfigLoader.loadMerged(temp);
        assertEquals("https://old.example", cfg.panelUrl());
        assertEquals("legacy", cfg.serverId());
        assertTrue(cfg.panelInsecureSsl());
        assertTrue(cfg.control().enabled());
    }

    @Test
    void migratorExtractsIdentityAndStripsYaml() throws Exception {
        Files.write(
                temp.resolve("config.yml"),
                ("panel-url: \"https://old.example\"\n"
                        + "server-id: \"legacy\"\n"
                        + "token: \"tok\"\n"
                        + "panel-insecure-ssl: true\n"
                        + "control:\n"
                        + "  enabled: true\n"
                        + "  port: 25580\n"
                        + "  token: \"c\"\n").getBytes(StandardCharsets.UTF_8));

        // Use on-disk defaults via a tiny ClassLoader resource — write defaults into temp and
        // load via custom loader that serves our operator default.
        ClassLoader loader = new ClassLoader() {
            @Override
            public java.io.InputStream getResourceAsStream(String name) {
                if ("config.yml".equals(name)) {
                    return new java.io.ByteArrayInputStream(
                            "config-version: 1\n".getBytes(StandardCharsets.UTF_8));
                }
                return null;
            }
        };

        ConfigMigrator.Result result = ConfigMigrator.ensureOperatorConfig(
                temp, loader, "config.yml", msg -> {
                });
        assertTrue(Files.isRegularFile(AeroIdentity.pathIn(temp)));
        assertFalse(result.config().containsKey("panel-url"));
        assertFalse(result.config().containsKey("token"));
        assertEquals(1, ((Number) result.config().get("config-version")).intValue());

        AeroConfig cfg = AeroConfigLoader.loadMerged(temp);
        assertEquals("https://old.example", cfg.panelUrl());
        assertEquals("legacy", cfg.serverId());
        assertTrue(cfg.panelInsecureSsl());
    }

    @Test
    void incompleteAeroAePreservesYamlControl() throws Exception {
        Files.write(
                temp.resolve("config.yml"),
                ("config-version: 1\n"
                        + "control:\n"
                        + "  enabled: true\n"
                        + "  bind: \"127.0.0.1\"\n"
                        + "  port: 25580\n"
                        + "  token: \"yaml-ctrl\"\n").getBytes(StandardCharsets.UTF_8));
        Files.write(
                AeroIdentity.pathIn(temp),
                ("{\n"
                        + "  \"panelUrl\": \"https://panel.local\",\n"
                        + "  \"serverId\": \"srv_1\",\n"
                        + "  \"token\": \"secret\"\n"
                        + "}\n").getBytes(StandardCharsets.UTF_8));

        AeroConfig cfg = AeroConfigLoader.loadMerged(temp);
        assertEquals("https://panel.local", cfg.panelUrl());
        assertTrue(cfg.control().enabled());
        assertEquals("yaml-ctrl", cfg.control().token());
    }

    @Test
    void migratorDoesNotStripYamlWhenAeroAeAlreadyExists() throws Exception {
        Files.write(
                temp.resolve("config.yml"),
                ("panel-url: \"https://yaml.example\"\n"
                        + "server-id: \"yaml-id\"\n"
                        + "token: \"yaml-tok\"\n"
                        + "control:\n"
                        + "  enabled: true\n"
                        + "  token: \"yaml-ctrl\"\n").getBytes(StandardCharsets.UTF_8));
        Files.write(
                AeroIdentity.pathIn(temp),
                ("{\n"
                        + "  \"panelUrl\": \"https://cloud.example\",\n"
                        + "  \"serverId\": \"cloud-id\",\n"
                        + "  \"token\": \"cloud-tok\"\n"
                        + "}\n").getBytes(StandardCharsets.UTF_8));

        ClassLoader loader = new ClassLoader() {
            @Override
            public java.io.InputStream getResourceAsStream(String name) {
                if ("config.yml".equals(name)) {
                    return new java.io.ByteArrayInputStream(
                            "config-version: 1\n".getBytes(StandardCharsets.UTF_8));
                }
                return null;
            }
        };

        ConfigMigrator.Result result = ConfigMigrator.ensureOperatorConfig(
                temp, loader, "config.yml", msg -> {
                });
        assertTrue(result.config().containsKey("panel-url"));
        assertTrue(result.config().containsKey("token"));
        assertTrue(result.config().containsKey("control"));
        assertEquals(1, ((Number) result.config().get("config-version")).intValue());

        AeroConfig cfg = AeroConfigLoader.loadMerged(temp);
        assertEquals("https://cloud.example", cfg.panelUrl());
        assertTrue(cfg.control().enabled());
        assertEquals("yaml-ctrl", cfg.control().token());
    }

    @Test
    void additiveMergeAddsMissingKeysOnly() {
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("config-version", 1);
        defaults.put("future-knob", "default");

        Map<String, Object> existing = new LinkedHashMap<>();
        existing.put("config-version", 1);
        existing.put("future-knob", "user");

        java.util.List<String> added = new java.util.ArrayList<>();
        Map<String, Object> merged = ConfigMigrator.deepMergeMissing(defaults, existing, "", added);
        assertEquals("user", merged.get("future-knob"));
        assertTrue(added.isEmpty());

        Map<String, Object> sparse = new LinkedHashMap<>();
        sparse.put("config-version", 1);
        added.clear();
        Map<String, Object> filled = ConfigMigrator.deepMergeMissing(defaults, sparse, "", added);
        assertEquals("default", filled.get("future-knob"));
        assertEquals(1, added.size());
        assertEquals("future-knob", added.get(0));
    }

    @Test
    void identityOverlayPreservesApiWhitelistFromOperatorYaml() throws Exception {
        Files.write(
                temp.resolve("config.yml"),
                ("config-version: 1\n"
                        + "api:\n"
                        + "  whitelist:\n"
                        + "    enabled: true\n"
                        + "    mode: enforce\n"
                        + "    allow-read-without-whitelist: true\n"
                        + "    allowed-plugins:\n"
                        + "      - AelionSigns\n"
                        + "      - AelionNPCs\n"
                        + "    allowed-packages:\n"
                        + "      - com.aelion.plugins\n").getBytes(StandardCharsets.UTF_8));
        Files.write(
                AeroIdentity.pathIn(temp),
                ("{\n"
                        + "  \"panelUrl\": \"https://panel.local\",\n"
                        + "  \"serverId\": \"srv_1\",\n"
                        + "  \"token\": \"secret\"\n"
                        + "}\n").getBytes(StandardCharsets.UTF_8));

        AeroConfig cfg = AeroConfigLoader.loadMerged(temp);
        assertTrue(cfg.apiWhitelist().enabled());
        assertEquals(AeroConfig.ApiWhitelistConfig.Mode.ENFORCE, cfg.apiWhitelist().mode());
        assertTrue(cfg.apiWhitelist().allowReadWithoutWhitelist());
        assertTrue(cfg.apiWhitelist().isAllowed("aelionsigns", "org.other.Class"));
        assertTrue(cfg.apiWhitelist().isAllowed("Unknown", "com.aelion.plugins.signs.Wall"));
        assertFalse(cfg.apiWhitelist().isAllowed("EvilPlugin", "com.evil.Spy"));
    }

    @Test
    void identityOverlayPreservesJoinQueueConfigFromOperatorYaml() throws Exception {
        Files.write(
                temp.resolve("config.yml"),
                ("config-version: 1\n"
                        + "join-queue:\n"
                        + "  enabled: true\n"
                        + "  max-wait-seconds: 60\n"
                        + "  max-queue-size: 350\n"
                        + "  actionbar-interval-ms: 2000\n").getBytes(StandardCharsets.UTF_8));
        Files.write(
                AeroIdentity.pathIn(temp),
                ("{\n"
                        + "  \"panelUrl\": \"https://panel.local\",\n"
                        + "  \"serverId\": \"srv_1\",\n"
                        + "  \"token\": \"secret\"\n"
                        + "}\n").getBytes(StandardCharsets.UTF_8));

        AeroConfig cfg = AeroConfigLoader.loadMerged(temp);
        assertTrue(cfg.joinQueue().enabled());
        assertEquals(60, cfg.joinQueue().maxWaitSeconds());
        assertEquals(350, cfg.joinQueue().maxQueueSize());
        assertEquals(2000L, cfg.joinQueue().actionbarIntervalMs());
    }

    @Test
    void identityWriteSetsOwnerOnlyPermissionsOnPosixAndPanelHostNeverLeaksCredentials() throws Exception {
        Path ae = AeroIdentity.pathIn(temp);
        AeroIdentity id = new AeroIdentity();
        id.setPanelUrl("https://panel.example");
        id.setServerId("srv_1");
        id.setToken("super-secret-token");
        AeroIdentity.write(ae, id);
        assertTrue(Files.isRegularFile(ae));
        if (temp.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            java.util.Set<java.nio.file.attribute.PosixFilePermission> perms = Files.getPosixFilePermissions(ae);
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(perms));
        }

        // Non-RFC2396 host with embedded credentials yields null URI.getHost() -> must NOT return raw panelUrl!
        AeroConfig badHost = new AeroConfig(
                "https://user:supersecret@my_panel/path",
                "srv_1",
                "tok",
                AeroConfig.ControlConfig.disabled());
        String display = badHost.panelHostForDisplay();
        assertFalse(display.contains("supersecret"));
        assertEquals("(invalid host)", display);
    }

    @Test
    void jsonMapperEnforcesNestingDepthAndDrainRequestCapsCountdown() {
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 64; i++) {
            deep.append("{\"a\":");
        }
        deep.append("1");
        for (int i = 0; i < 64; i++) {
            deep.append('}');
        }
        org.junit.jupiter.api.Assertions.assertThrows(
                Exception.class,
                () -> com.aelion.aero.common.json.AeroJson.mapper().readTree(deep.toString()));

        com.aelion.aero.common.control.ControlDrainRequest drain =
                new com.aelion.aero.common.control.ControlDrainRequest();
        drain.setCountdownSeconds(Integer.MAX_VALUE);
        assertEquals(
                com.aelion.aero.common.control.ControlDrainRequest.MAX_COUNTDOWN_SECONDS,
                drain.countdownSecondsOrDefault(10));
    }

    @Test
    void identityPreservesMessagesConfigAndFriendlyGroupNameStripsEphemeralSuffixes() throws Exception {
        Files.write(temp.resolve("config.yml"), (
                "config-version: 1\n"
                        + "messages:\n"
                        + "  network-name: \"ExampleNet\"\n"
                        + "  proxy-shutdown: \"<gold><network> rebooting</gold>\"\n"
                        + "  fallback-rescue:\n"
                        + "    enabled: false\n"
                        + "    message: \"<gray>Moved <group> -> <target_group></gray>\"\n"
                        + "  no-fallback:\n"
                        + "    enabled: false\n"
                        + "    message: \"<red>No lobby for <group></red>\"\n").getBytes(StandardCharsets.UTF_8));
        Files.write(AeroIdentity.pathIn(temp), (
                "{\n"
                        + "  \"panelUrl\": \"https://panel.example\",\n"
                        + "  \"serverId\": \"proxy-1\",\n"
                        + "  \"token\": \"tok\"\n"
                        + "}\n").getBytes(StandardCharsets.UTF_8));

        AeroConfig cfg = AeroConfigLoader.loadMerged(temp);
        assertEquals("ExampleNet", cfg.messages().networkName());
        assertEquals("<gold><network> rebooting</gold>", cfg.messages().proxyShutdown());
        assertFalse(cfg.messages().fallbackRescueEnabled());
        assertFalse(cfg.messages().noFallbackEnabled());
        assertEquals("<gray>Moved <group> -> <target_group></gray>", cfg.messages().fallbackRescueMessage());

        assertEquals("lobby", AeroConfig.MessagesConfig.friendlyGroupName("lobby-my4mzlr3-1"));
        assertEquals("bedwars-4x2", AeroConfig.MessagesConfig.friendlyGroupName("bedwars-4x2-my1ehzog-1"));
        assertEquals("solo", AeroConfig.MessagesConfig.friendlyGroupName("solo-my5uoub5-drain"));
        assertEquals("jumphero", AeroConfig.MessagesConfig.friendlyGroupName("jumphero-my5uoqm9-heal"));
        assertEquals("lobby", AeroConfig.MessagesConfig.friendlyGroupName("lobby-2"));
        assertEquals("hub", AeroConfig.MessagesConfig.friendlyGroupName("hub"));
    }
}
