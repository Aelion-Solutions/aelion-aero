package com.aelion.aero.common.config;

import com.aelion.aero.common.json.AeroJson;
import com.aelion.aero.common.util.Strings;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Cloud-owned (or manually created) identity file {@code aero.ae} — panel URL, tokens, control.
 * Operator knobs live in {@code config.yml}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class AeroIdentity {

    public static final String FILE_NAME = "aero.ae";
    public static final String SIDECAR_FILE_NAME = ".aelion-aero.ae";
    private static final long MAX_IDENTITY_FILE_BYTES = 256L * 1024L;
    private static final Set<PosixFilePermission> OWNER_READ_WRITE =
            PosixFilePermissions.fromString("rw-------");

    @JsonProperty("panelUrl")
    private String panelUrl = "";

    @JsonProperty("serverId")
    private String serverId = "";

    @JsonProperty("token")
    private String token = "";

    @JsonProperty("panelInsecureSsl")
    private boolean panelInsecureSsl;

    @JsonProperty("control")
    private ControlIdentity control = new ControlIdentity();

    @JsonProperty("readinessGate")
    @JsonAlias({"readiness-gate", "readiness_gate"})
    private Map<String, Object> readinessGate;

    public AeroIdentity() {
    }

    public static Path pathIn(Path dataDirectory) {
        return dataDirectory.resolve(FILE_NAME);
    }

    public static Path sidecarPathIn(Path dataDirectory) {
        return dataDirectory.resolve(SIDECAR_FILE_NAME);
    }

    public static AeroIdentity empty() {
        return new AeroIdentity();
    }

    public static AeroIdentity load(Path path) throws IOException {
        if (path == null || !Files.isRegularFile(path)) {
            return empty();
        }
        long size = Files.size(path);
        if (size > MAX_IDENTITY_FILE_BYTES) {
            throw new IOException(path.getFileName() + " exceeds maximum allowed size ("
                    + MAX_IDENTITY_FILE_BYTES + " bytes)");
        }
        byte[] rawBytes = Files.readAllBytes(path);
        String text = new String(rawBytes, StandardCharsets.UTF_8);
        if (Strings.isBlank(text)) {
            return empty();
        }
        boolean looksJson = startsWithJsonObject(text);
        try {
            AeroIdentity identity = looksJson
                    ? AeroJson.secretMapper().readValue(text, AeroIdentity.class)
                    : AeroConfigLoader.YAML.readValue(text, AeroIdentity.class);
            return identity == null ? empty() : identity;
        } catch (JsonProcessingException e) {
            String fileName = path.getFileName() == null ? FILE_NAME : path.getFileName().toString();
            throw AeroConfigLoader.sanitizedYamlParseException(fileName, e);
        }
    }

    private static boolean startsWithJsonObject(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isWhitespace(c) && c != '\uFEFF') {
                return c == '{';
            }
        }
        return false;
    }

    public static void write(Path path, AeroIdentity identity) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] bytes = AeroJson.secretMapper().writerWithDefaultPrettyPrinter().writeValueAsBytes(identity);
        Path tmp = path.resolveSibling(path.getFileName().toString() + ".tmp");
        try {
            Files.deleteIfExists(tmp);
            boolean posix = supportsPosix(parent != null ? parent : path);
            if (posix) {
                Files.createFile(tmp, PosixFilePermissions.asFileAttribute(OWNER_READ_WRITE));
                Files.write(tmp, bytes, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            } else {
                Files.write(tmp, bytes);
            }
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            if (posix) {
                try {
                    Files.setPosixFilePermissions(path, OWNER_READ_WRITE);
                } catch (UnsupportedOperationException ignored) {
                    // non-POSIX store
                }
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best effort cleanup
            }
            throw e;
        }
    }

    private static boolean supportsPosix(Path path) {
        try {
            return path != null
                    && path.getFileSystem() != null
                    && path.getFileSystem().supportedFileAttributeViews().contains("posix");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Build identity from legacy {@code config.yml} keys (pre two-file layout).
     */
    public static AeroIdentity fromLegacyConfigMap(java.util.Map<String, Object> root) {
        AeroIdentity identity = new AeroIdentity();
        if (root == null) {
            return identity;
        }
        identity.panelUrl = stringVal(root.get("panel-url"));
        identity.serverId = stringVal(root.get("server-id"));
        identity.token = stringVal(root.get("token"));
        identity.panelInsecureSsl = boolVal(root.get("panel-insecure-ssl"), false);
        Object controlObj = root.get("control");
        if (controlObj instanceof java.util.Map) {
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> map = (java.util.Map<String, Object>) controlObj;
            identity.control = ControlIdentity.fromMap(map);
        }
        return identity;
    }

    public boolean hasAnyIdentityFields() {
        return Strings.isNotBlank(panelUrl)
                || Strings.isNotBlank(serverId)
                || Strings.isNotBlank(token)
                || (control != null && control.hasAnyFields());
    }

    /**
     * Overlay identity onto a base config (typically operator YAML + defaults).
     * Identity fields always win when this file is present.
     */
    public AeroConfig applyOnto(AeroConfig base) {
        AeroConfig.ControlConfig baseControl =
                base == null ? AeroConfig.ControlConfig.disabled() : base.control();
        AeroConfig.ControlConfig mergedControl = control == null
                ? baseControl
                : control.toControlConfig(baseControl);
        String url = panelUrl == null ? "" : panelUrl.trim();
        String id = serverId == null ? "" : serverId.trim();
        String tok = token == null ? "" : token.trim();
        AeroConfig.ApiWhitelistConfig baseWhitelist =
                base == null ? AeroConfig.ApiWhitelistConfig.disabled() : base.apiWhitelist();
        AeroConfig.JoinQueueConfig baseJoinQueue =
                base == null ? AeroConfig.JoinQueueConfig.defaults() : base.joinQueue();
        AeroConfig.ShutdownMessagesConfig baseShutdownMessages =
                base == null ? AeroConfig.ShutdownMessagesConfig.defaults() : base.shutdownMessages();
        ReadinessGateConfig baseReadiness =
                base == null ? ReadinessGateConfig.defaults() : base.readinessGate();
        ReadinessGateConfig mergedReadiness = baseReadiness;
        if (readinessGate != null && !readinessGate.isEmpty()
                && baseReadiness.equals(ReadinessGateConfig.defaults())) {
            mergedReadiness = ReadinessGateConfig.fromMap(readinessGate);
        }
        return new AeroConfig(
                url,
                id,
                tok,
                panelInsecureSsl,
                mergedControl,
                baseWhitelist,
                baseJoinQueue,
                baseShutdownMessages,
                mergedReadiness)
                .withLocalModules(base == null ? Collections.<String>emptyList() : base.localModules());
    }

    public Map<String, Object> readinessGate() {
        return readinessGate;
    }

    public void setReadinessGate(Map<String, Object> readinessGate) {
        this.readinessGate = readinessGate;
    }

    public String panelUrl() {
        return panelUrl == null ? "" : panelUrl.trim();
    }

    public void setPanelUrl(String panelUrl) {
        this.panelUrl = panelUrl;
    }

    public String serverId() {
        return serverId == null ? "" : serverId.trim();
    }

    public void setServerId(String serverId) {
        this.serverId = serverId;
    }

    public String token() {
        return token == null ? "" : token.trim();
    }

    public void setToken(String token) {
        this.token = token;
    }

    public boolean panelInsecureSsl() {
        return panelInsecureSsl;
    }

    public void setPanelInsecureSsl(boolean panelInsecureSsl) {
        this.panelInsecureSsl = panelInsecureSsl;
    }

    public ControlIdentity control() {
        return control == null ? new ControlIdentity() : control;
    }

    public void setControl(ControlIdentity control) {
        this.control = control;
    }

    private static String stringVal(Object value) {
        return value == null ? "" : Objects.toString(value, "").trim();
    }

    private static boolean boolVal(Object value, boolean defaultValue) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value == null) {
            return defaultValue;
        }
        return Boolean.parseBoolean(Objects.toString(value));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static final class ControlIdentity {
        @JsonProperty("enabled")
        private boolean enabled;

        @JsonProperty("bind")
        private String bind = "127.0.0.1";

        @JsonProperty("port")
        private int port = 25580;

        @JsonProperty("token")
        private String token = "";

        public ControlIdentity() {
        }

        static ControlIdentity fromMap(java.util.Map<String, Object> map) {
            ControlIdentity c = new ControlIdentity();
            c.enabled = boolVal(map.get("enabled"), false);
            String bind = stringVal(map.get("bind"));
            c.bind = bind.isEmpty() ? "127.0.0.1" : bind;
            c.port = intVal(map.get("port"), 25580);
            c.token = stringVal(map.get("token"));
            return c;
        }

        boolean hasAnyFields() {
            return enabled || Strings.isNotBlank(token) || (port > 0 && port != 25580)
                    || (bind != null && !"127.0.0.1".equals(bind.trim()));
        }

        AeroConfig.ControlConfig toControlConfig(AeroConfig.ControlConfig fallback) {
            // Incomplete aero.ae (panel identity only, no control block) must not wipe
            // operator YAML control with Java defaults (enabled=false, empty token).
            if (!hasAnyFields()) {
                return fallback;
            }
            String b = Strings.isBlank(bind) ? fallback.bind() : bind.trim();
            int p = port <= 0 ? fallback.port() : port;
            String t = Strings.isBlank(token) ? fallback.token() : token.trim();
            return new AeroConfig.ControlConfig(enabled, b, p, t);
        }

        public boolean enabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String bind() {
            return bind;
        }

        public void setBind(String bind) {
            this.bind = bind;
        }

        public int port() {
            return port;
        }

        public void setPort(int port) {
            this.port = port;
        }

        public String token() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }

        private static int intVal(Object value, int defaultValue) {
            if (value instanceof Number) {
                return ((Number) value).intValue();
            }
            if (value == null) {
                return defaultValue;
            }
            try {
                return Integer.parseInt(Objects.toString(value).trim());
            } catch (NumberFormatException e) {
                return defaultValue;
            }
        }
    }
}
