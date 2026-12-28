package com.aelion.aero.common.config;

import com.aelion.aero.common.ControlApi;
import com.aelion.aero.common.control.ShutdownMessageFormatter;
import com.aelion.aero.common.util.Strings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Runtime configuration shared by Paper and Velocity.
 */
public final class AeroConfig {

    private final String panelUrl;
    private final String serverId;
    private final String token;
    private final boolean panelInsecureSsl;
    private final ControlConfig control;
    private final ApiWhitelistConfig apiWhitelist;
    private final JoinQueueConfig joinQueue;
    private final ShutdownMessagesConfig shutdownMessages;
    private final ReadinessGateConfig readinessGate;
    private final List<String> localModules;

    public AeroConfig(String panelUrl, String serverId, String token, ControlConfig control) {
        this(
                panelUrl,
                serverId,
                token,
                false,
                control,
                ApiWhitelistConfig.disabled(),
                JoinQueueConfig.defaults(),
                ShutdownMessagesConfig.defaults(),
                ReadinessGateConfig.defaults());
    }

    public AeroConfig(
            String panelUrl,
            String serverId,
            String token,
            boolean panelInsecureSsl,
            ControlConfig control
    ) {
        this(
                panelUrl,
                serverId,
                token,
                panelInsecureSsl,
                control,
                ApiWhitelistConfig.disabled(),
                JoinQueueConfig.defaults(),
                ShutdownMessagesConfig.defaults(),
                ReadinessGateConfig.defaults());
    }

    public AeroConfig(
            String panelUrl,
            String serverId,
            String token,
            boolean panelInsecureSsl,
            ControlConfig control,
            ApiWhitelistConfig apiWhitelist
    ) {
        this(
                panelUrl,
                serverId,
                token,
                panelInsecureSsl,
                control,
                apiWhitelist,
                JoinQueueConfig.defaults(),
                ShutdownMessagesConfig.defaults(),
                ReadinessGateConfig.defaults());
    }

    public AeroConfig(
            String panelUrl,
            String serverId,
            String token,
            boolean panelInsecureSsl,
            ControlConfig control,
            ApiWhitelistConfig apiWhitelist,
            JoinQueueConfig joinQueue
    ) {
        this(
                panelUrl,
                serverId,
                token,
                panelInsecureSsl,
                control,
                apiWhitelist,
                joinQueue,
                ShutdownMessagesConfig.defaults(),
                ReadinessGateConfig.defaults());
    }

    public AeroConfig(
            String panelUrl,
            String serverId,
            String token,
            boolean panelInsecureSsl,
            ControlConfig control,
            ApiWhitelistConfig apiWhitelist,
            JoinQueueConfig joinQueue,
            ShutdownMessagesConfig shutdownMessages
    ) {
        this(
                panelUrl,
                serverId,
                token,
                panelInsecureSsl,
                control,
                apiWhitelist,
                joinQueue,
                shutdownMessages,
                ReadinessGateConfig.defaults());
    }

    public AeroConfig(
            String panelUrl,
            String serverId,
            String token,
            boolean panelInsecureSsl,
            ControlConfig control,
            ApiWhitelistConfig apiWhitelist,
            JoinQueueConfig joinQueue,
            ShutdownMessagesConfig shutdownMessages,
            ReadinessGateConfig readinessGate
    ) {
        this(
                panelUrl,
                serverId,
                token,
                panelInsecureSsl,
                control,
                apiWhitelist,
                joinQueue,
                shutdownMessages,
                readinessGate,
                Collections.<String>emptyList());
    }

    private AeroConfig(
            String panelUrl,
            String serverId,
            String token,
            boolean panelInsecureSsl,
            ControlConfig control,
            ApiWhitelistConfig apiWhitelist,
            JoinQueueConfig joinQueue,
            ShutdownMessagesConfig shutdownMessages,
            ReadinessGateConfig readinessGate,
            List<String> localModules
    ) {
        this.panelUrl = panelUrl == null ? "" : panelUrl.trim();
        this.serverId = serverId == null ? "" : serverId.trim();
        this.token = token == null ? "" : token.trim();
        this.panelInsecureSsl = panelInsecureSsl;
        this.control = control == null ? ControlConfig.disabled() : control;
        this.apiWhitelist = apiWhitelist == null ? ApiWhitelistConfig.disabled() : apiWhitelist;
        this.joinQueue = joinQueue == null ? JoinQueueConfig.defaults() : joinQueue;
        this.shutdownMessages = shutdownMessages == null ? ShutdownMessagesConfig.defaults() : shutdownMessages;
        this.readinessGate = readinessGate == null ? ReadinessGateConfig.defaults() : readinessGate;
        this.localModules = Collections.unmodifiableList(new ArrayList<String>(localModules));
    }

    public static AeroConfig empty() {
        return new AeroConfig(
                "",
                "",
                "",
                false,
                ControlConfig.disabled(),
                ApiWhitelistConfig.disabled(),
                JoinQueueConfig.defaults(),
                ShutdownMessagesConfig.defaults());
    }

    /**
     * Fail-closed fallback configuration used when {@code config.yml} fails to parse on startup.
     * Enables {@code api.whitelist} in {@code ENFORCE} mode with empty allowlists so no external
     * plugin can call {@code AeroFleetService} until the broken configuration is fixed.
     */
    public static AeroConfig failClosed() {
        return new AeroConfig(
                "",
                "",
                "",
                false,
                ControlConfig.disabled(),
                ApiWhitelistConfig.failClosed(),
                JoinQueueConfig.defaults(),
                ShutdownMessagesConfig.defaults());
    }

    public String panelUrl() {
        return panelUrl;
    }

    public String serverId() {
        return serverId;
    }

    public String token() {
        return token;
    }

    /**
     * When true, panel HTTPS skips certificate and hostname verification (local/dev only).
     */
    public boolean panelInsecureSsl() {
        return panelInsecureSsl;
    }

    public ControlConfig control() {
        return control;
    }

    public ApiWhitelistConfig apiWhitelist() {
        return apiWhitelist;
    }

    public JoinQueueConfig joinQueue() {
        return joinQueue;
    }

    public ShutdownMessagesConfig shutdownMessages() {
        return shutdownMessages;
    }

    public ReadinessGateConfig readinessGate() {
        return readinessGate;
    }

    /** Module ids from {@code modules.local}, loaded for development without {@code modules.json}. */
    public List<String> localModules() {
        return localModules;
    }

    AeroConfig withLocalModules(List<String> nextLocalModules) {
        return new AeroConfig(
                panelUrl,
                serverId,
                token,
                panelInsecureSsl,
                control,
                apiWhitelist,
                joinQueue,
                shutdownMessages,
                readinessGate,
                nextLocalModules);
    }

    public AeroConfig withReadinessGate(ReadinessGateConfig nextReadinessGate) {
        return new AeroConfig(
                panelUrl,
                serverId,
                token,
                panelInsecureSsl,
                control,
                apiWhitelist,
                joinQueue,
                shutdownMessages,
                nextReadinessGate,
                localModules);
    }

    public boolean isPanelConfigured() {
        return !panelUrl.isEmpty() && !token.isEmpty() && !serverId.isEmpty();
    }

    /**
     * Host portion of panel URL for display (never includes credentials).
     */
    public String panelHostForDisplay() {
        if (panelUrl.isEmpty()) {
            return "(not set)";
        }
        try {
            java.net.URI uri = java.net.URI.create(panelUrl);
            String host = uri.getHost();
            return Strings.isBlank(host) ? "(invalid host)" : host;
        } catch (IllegalArgumentException e) {
            return "(invalid url)";
        }
    }

    @SuppressWarnings("unchecked")
    public static AeroConfig fromMap(Map<String, Object> root) {
        if (root == null) {
            return new AeroConfig("", "", "", false, ControlConfig.disabled());
        }
        String panelUrl = stringVal(root.get("panel-url"));
        String serverId = stringVal(root.get("server-id"));
        String token = stringVal(root.get("token"));
        boolean panelInsecureSsl = boolVal(root.get("panel-insecure-ssl"), false);
        Object controlObj = root.get("control");
        ControlConfig control = ControlConfig.disabled();
        if (controlObj instanceof Map) {
            control = ControlConfig.fromMap((Map<String, Object>) controlObj);
        }
        ApiWhitelistConfig apiWhitelist = ApiWhitelistConfig.disabled();
        Object apiObj = root.get("api");
        if (apiObj instanceof Map) {
            Object wlObj = ((Map<String, Object>) apiObj).get("whitelist");
            if (wlObj instanceof Map) {
                apiWhitelist = ApiWhitelistConfig.fromMap((Map<String, Object>) wlObj);
            }
        }
        JoinQueueConfig joinQueue = JoinQueueConfig.defaults();
        Object jqObj = root.get("join-queue");
        if (jqObj instanceof Map) {
            joinQueue = JoinQueueConfig.fromMap((Map<String, Object>) jqObj);
        }
        ShutdownMessagesConfig shutdownMessages = ShutdownMessagesConfig.defaults();
        Object smObj = root.get("shutdown-messages");
        if (smObj instanceof Map) {
            shutdownMessages = ShutdownMessagesConfig.fromMap((Map<String, Object>) smObj);
        }
        ReadinessGateConfig readinessGate = ReadinessGateConfig.defaults();
        Map<String, Object> rgMap = ReadinessGateConfig.extractRawSection(root);
        if (rgMap != null) {
            readinessGate = ReadinessGateConfig.fromMap(rgMap);
        }
        List<String> localModules = Collections.emptyList();
        Object modulesObj = root.get("modules");
        if (modulesObj instanceof Map) {
            localModules = ApiWhitelistConfig.stringList(((Map<String, Object>) modulesObj).get("local"));
        }
        return new AeroConfig(
                panelUrl,
                serverId,
                token,
                panelInsecureSsl,
                control,
                apiWhitelist,
                joinQueue,
                shutdownMessages,
                readinessGate,
                localModules);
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

    public static final class ControlConfig {
        private final boolean enabled;
        private final String bind;
        private final int port;
        private final String token;

        public ControlConfig(boolean enabled, String bind, int port, String token) {
            this.enabled = enabled;
            this.bind = Strings.isBlank(bind) ? ControlApi.DEFAULT_BIND : bind.trim();
            this.port = port <= 0 ? ControlApi.DEFAULT_PORT : port;
            this.token = token == null ? "" : token.trim();
        }

        public static ControlConfig disabled() {
            return new ControlConfig(false, ControlApi.DEFAULT_BIND, ControlApi.DEFAULT_PORT, "");
        }

        public boolean enabled() {
            return enabled;
        }

        public String bind() {
            return bind;
        }

        public int port() {
            return port;
        }

        public String token() {
            return token;
        }

        public boolean isLoopbackBind() {
            String host = bind.toLowerCase(Locale.ROOT);
            return "127.0.0.1".equals(host)
                    || "localhost".equals(host)
                    || "::1".equals(host)
                    || "[::1]".equals(host);
        }

        public static ControlConfig fromMap(Map<String, Object> map) {
            boolean enabled = boolVal(map.get("enabled"), false);
            String bind = stringVal(map.get("bind"));
            if (bind.isEmpty()) {
                bind = ControlApi.DEFAULT_BIND;
            }
            int port = intVal(map.get("port"), ControlApi.DEFAULT_PORT);
            String token = stringVal(map.get("token"));
            return new ControlConfig(enabled, bind, port, token);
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

    /**
     * Operator-configured plugin/package allowlist for {@code AeroFleetService} callers.
     */
    public static final class ApiWhitelistConfig {
        public enum Mode {
            ENFORCE,
            WARN;

            static Mode parse(String raw) {
                if (raw == null) {
                    return ENFORCE;
                }
                return "warn".equalsIgnoreCase(raw.trim()) ? WARN : ENFORCE;
            }
        }

        private final boolean enabled;
        private final Mode mode;
        private final boolean allowReadWithoutWhitelist;
        private final Set<String> allowedPlugins;
        private final List<String> allowedPackages;

        public ApiWhitelistConfig(
                boolean enabled,
                Mode mode,
                boolean allowReadWithoutWhitelist,
                List<String> allowedPlugins,
                List<String> allowedPackages
        ) {
            this.enabled = enabled;
            this.mode = mode == null ? Mode.ENFORCE : mode;
            this.allowReadWithoutWhitelist = allowReadWithoutWhitelist;
            Set<String> plugins = new LinkedHashSet<String>();
            if (allowedPlugins != null) {
                for (String p : allowedPlugins) {
                    if (p != null) {
                        String norm = p.trim().toLowerCase(Locale.ROOT);
                        if (!norm.isEmpty()) {
                            plugins.add(norm);
                        }
                    }
                }
            }
            this.allowedPlugins = Collections.unmodifiableSet(plugins);
            List<String> pkgs = new ArrayList<String>();
            if (allowedPackages != null) {
                for (String pkg : allowedPackages) {
                    if (pkg != null) {
                        String norm = pkg.trim();
                        if (!norm.isEmpty()) {
                            if (norm.endsWith(".*")) {
                                norm = norm.substring(0, norm.length() - 1);
                            } else if (!norm.endsWith(".")) {
                                norm = norm + ".";
                            }
                            pkgs.add(norm);
                        }
                    }
                }
            }
            this.allowedPackages = Collections.unmodifiableList(pkgs);
        }

        public static ApiWhitelistConfig disabled() {
            return new ApiWhitelistConfig(
                    false,
                    Mode.ENFORCE,
                    false,
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList()
            );
        }

        /**
         * Fail-closed whitelist denying all external plugin callers while permitting genuine
         * internal Aero calls.
         */
        public static ApiWhitelistConfig failClosed() {
            return new ApiWhitelistConfig(
                    true,
                    Mode.ENFORCE,
                    false,
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList()
            );
        }

        public boolean enabled() {
            return enabled;
        }

        public Mode mode() {
            return mode;
        }

        public boolean allowReadWithoutWhitelist() {
            return allowReadWithoutWhitelist;
        }

        public Set<String> allowedPlugins() {
            return allowedPlugins;
        }

        public List<String> allowedPackages() {
            return allowedPackages;
        }

        public boolean isAllowed(String pluginName, String className) {
            if (!enabled) {
                return true;
            }
            if (pluginName != null) {
                String normPlugin = pluginName.trim().toLowerCase(Locale.ROOT);
                if (!normPlugin.isEmpty() && allowedPlugins.contains(normPlugin)) {
                    return true;
                }
            }
            if (className != null && !className.trim().isEmpty()) {
                String cls = className.trim();
                for (String prefix : allowedPackages) {
                    if (cls.startsWith(prefix)) {
                        return true;
                    }
                }
            }
            return false;
        }

        public static ApiWhitelistConfig fromMap(Map<String, Object> map) {
            if (map == null) {
                return disabled();
            }
            boolean enabled = boolVal(map.get("enabled"), false);
            Mode mode = Mode.parse(stringVal(map.get("mode")));
            boolean allowRead = boolVal(map.get("allow-read-without-whitelist"), false);
            List<String> plugins = stringList(map.get("allowed-plugins"));
            List<String> packages = stringList(map.get("allowed-packages"));
            return new ApiWhitelistConfig(enabled, mode, allowRead, plugins, packages);
        }

        private static List<String> stringList(Object raw) {
            if (!(raw instanceof List)) {
                return Collections.emptyList();
            }
            List<String> out = new ArrayList<String>();
            for (Object item : (List<?>) raw) {
                if (item != null) {
                    String s = Objects.toString(item, "").trim();
                    if (!s.isEmpty()) {
                        out.add(s);
                    }
                }
            }
            return out;
        }
    }

    /**
     * Auto-scale join queue settings on proxies ({@code join-queue} in {@code config.yml}).
     */
    public static final class JoinQueueConfig {

        public static final boolean DEFAULT_ENABLED = true;
        public static final int DEFAULT_MAX_WAIT_SECONDS = 45;
        public static final int DEFAULT_MAX_QUEUE_SIZE = 200;
        public static final int DEFAULT_MAX_PER_GROUP_SIZE = 100;
        public static final long DEFAULT_ACTIONBAR_INTERVAL_MS = 1500L;
        public static final int DEFAULT_PARTY_PASS_SECONDS = 15;

        private final boolean enabled;
        private final int maxWaitSeconds;
        private final int maxQueueSize;
        private final int maxPerGroupSize;
        private final long actionbarIntervalMs;
        private final int partyPassSeconds;

        public JoinQueueConfig(
                boolean enabled,
                int maxWaitSeconds,
                int maxQueueSize,
                long actionbarIntervalMs
        ) {
            this(enabled, maxWaitSeconds, maxQueueSize,
                    Math.min(DEFAULT_MAX_PER_GROUP_SIZE, maxQueueSize < 1 ? 1 : maxQueueSize),
                    actionbarIntervalMs);
        }

        public JoinQueueConfig(
                boolean enabled,
                int maxWaitSeconds,
                int maxQueueSize,
                int maxPerGroupSize,
                long actionbarIntervalMs
        ) {
            this(enabled, maxWaitSeconds, maxQueueSize, maxPerGroupSize, actionbarIntervalMs,
                    DEFAULT_PARTY_PASS_SECONDS);
        }

        public JoinQueueConfig(
                boolean enabled,
                int maxWaitSeconds,
                int maxQueueSize,
                int maxPerGroupSize,
                long actionbarIntervalMs,
                int partyPassSeconds
        ) {
            this.enabled = enabled;
            this.maxWaitSeconds = maxWaitSeconds < 1 ? 1 : maxWaitSeconds;
            this.maxQueueSize = maxQueueSize < 1 ? 1 : maxQueueSize;
            int clampedGroup = maxPerGroupSize < 1 ? 1 : maxPerGroupSize;
            this.maxPerGroupSize = Math.min(clampedGroup, this.maxQueueSize);
            this.actionbarIntervalMs = actionbarIntervalMs < 250L ? 250L : actionbarIntervalMs;
            this.partyPassSeconds = Math.max(0, partyPassSeconds);
        }

        public static JoinQueueConfig defaults() {
            return new JoinQueueConfig(
                    DEFAULT_ENABLED,
                    DEFAULT_MAX_WAIT_SECONDS,
                    DEFAULT_MAX_QUEUE_SIZE,
                    DEFAULT_MAX_PER_GROUP_SIZE,
                    DEFAULT_ACTIONBAR_INTERVAL_MS);
        }

        public boolean enabled() {
            return enabled;
        }

        public int maxWaitSeconds() {
            return maxWaitSeconds;
        }

        public int maxQueueSize() {
            return maxQueueSize;
        }

        public int maxPerGroupSize() {
            return maxPerGroupSize;
        }

        public long actionbarIntervalMs() {
            return actionbarIntervalMs;
        }

        /** How long smaller queue entries may pass a party that does not fit yet. */
        public int partyPassSeconds() {
            return partyPassSeconds;
        }

        public static JoinQueueConfig fromMap(Map<String, Object> map) {
            if (map == null) {
                return defaults();
            }
            boolean enabled = boolVal(map.get("enabled"), DEFAULT_ENABLED);
            int maxWait = intVal(map.get("max-wait-seconds"), DEFAULT_MAX_WAIT_SECONDS);
            int maxSize = intVal(map.get("max-queue-size"), DEFAULT_MAX_QUEUE_SIZE);
            int maxPerGroup = intVal(map.get("max-per-group-queue-size"),
                    Math.min(DEFAULT_MAX_PER_GROUP_SIZE, maxSize < 1 ? 1 : maxSize));
            long intervalMs = longVal(map.get("actionbar-interval-ms"), DEFAULT_ACTIONBAR_INTERVAL_MS);
            int partyPass = intVal(map.get("party-pass-seconds"), DEFAULT_PARTY_PASS_SECONDS);
            return new JoinQueueConfig(enabled, maxWait, maxSize, maxPerGroup, intervalMs, partyPass);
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

        private static long longVal(Object value, long defaultValue) {
            if (value instanceof Number) {
                return ((Number) value).longValue();
            }
            if (value == null) {
                return defaultValue;
            }
            try {
                return Long.parseLong(Objects.toString(value).trim());
            } catch (NumberFormatException e) {
                return defaultValue;
            }
        }
    }

    /**
     * Configurable shutdown and lobby-rescue messages ({@code shutdown-messages} in {@code config.yml}).
     *
     * <p>Setting any individual message template to blank ({@code ""}) or {@code false} (or setting
     * its optional {@code <key>-enabled: false} flag) disables Aero's override for that scenario so
     * downstream proxy or lobby plugins can own it cleanly.
     */
    public static final class ShutdownMessagesConfig {

        public static final boolean DEFAULT_ENABLED = true;
        public static final boolean DEFAULT_PRESERVE_CUSTOM_REASONS = true;
        public static final String DEFAULT_NETWORK_NAME = "Aelion Cloud";
        public static final String DEFAULT_PROXY_SHUTDOWN =
                "<bold><#A98FFF>Network Restarting</#A98FFF></bold>\n\n"
                        + "<gray>This proxy is restarting for maintenance or an update.</gray>\n"
                        + "<dark_gray>Please reconnect in a few seconds.</dark_gray>";
        public static final String DEFAULT_BACKEND_RESCUED_CHAT =
                "<#A98FFF>▸</#A98FFF> <gray><server> is restarting — moved you to <white><target></white>.</gray>";
        public static final String DEFAULT_BACKEND_NO_LOBBY =
                "<bold><#F59E0B>Server Restarting</#F59E0B></bold>\n\n"
                        + "<gray><server> is shutting down and no fallback lobby is currently available.</gray>\n"
                        + "<dark_gray>Please reconnect shortly.</dark_gray>";
        public static final String DEFAULT_MAINTENANCE_DRAIN =
                "<bold><#F59E0B>Scheduled Maintenance</#F59E0B></bold>\n\n"
                        + "<gray>This server is currently draining for maintenance.</gray>\n"
                        + "<dark_gray>Check back in a moment.</dark_gray>";

        private final boolean enabled;
        private final boolean preserveCustomReasons;
        private final String networkName;
        private final String proxyShutdown;
        private final String backendRescuedChat;
        private final String backendNoLobby;
        private final String maintenanceDrain;

        public ShutdownMessagesConfig(
                boolean enabled,
                boolean preserveCustomReasons,
                String networkName,
                String proxyShutdown,
                String backendRescuedChat,
                String backendNoLobby,
                String maintenanceDrain
        ) {
            this.enabled = enabled;
            this.preserveCustomReasons = preserveCustomReasons;
            this.networkName = Strings.isBlank(networkName)
                    ? DEFAULT_NETWORK_NAME
                    : capLength(networkName.trim(), ShutdownMessageFormatter.MAX_PLACEHOLDER_LENGTH);
            this.proxyShutdown = capLength(
                    proxyShutdown == null ? "" : proxyShutdown.trim(),
                    ShutdownMessageFormatter.MAX_TEMPLATE_LENGTH);
            this.backendRescuedChat = capLength(
                    backendRescuedChat == null ? "" : backendRescuedChat.trim(),
                    ShutdownMessageFormatter.MAX_TEMPLATE_LENGTH);
            this.backendNoLobby = capLength(
                    backendNoLobby == null ? "" : backendNoLobby.trim(),
                    ShutdownMessageFormatter.MAX_TEMPLATE_LENGTH);
            this.maintenanceDrain = capLength(
                    maintenanceDrain == null ? "" : maintenanceDrain.trim(),
                    ShutdownMessageFormatter.MAX_TEMPLATE_LENGTH);
        }

        private static String capLength(String value, int maxLen) {
            if (value == null || value.length() <= maxLen) {
                return value == null ? "" : value;
            }
            return value.substring(0, maxLen);
        }

        public static ShutdownMessagesConfig defaults() {
            return new ShutdownMessagesConfig(
                    DEFAULT_ENABLED,
                    DEFAULT_PRESERVE_CUSTOM_REASONS,
                    DEFAULT_NETWORK_NAME,
                    DEFAULT_PROXY_SHUTDOWN,
                    DEFAULT_BACKEND_RESCUED_CHAT,
                    DEFAULT_BACKEND_NO_LOBBY,
                    DEFAULT_MAINTENANCE_DRAIN);
        }

        public static ShutdownMessagesConfig disabled() {
            return new ShutdownMessagesConfig(
                    false,
                    DEFAULT_PRESERVE_CUSTOM_REASONS,
                    DEFAULT_NETWORK_NAME,
                    DEFAULT_PROXY_SHUTDOWN,
                    DEFAULT_BACKEND_RESCUED_CHAT,
                    DEFAULT_BACKEND_NO_LOBBY,
                    DEFAULT_MAINTENANCE_DRAIN);
        }

        public boolean enabled() {
            return enabled;
        }

        public boolean preserveCustomReasons() {
            return preserveCustomReasons;
        }

        public String networkName() {
            return networkName;
        }

        public String proxyShutdown() {
            return proxyShutdown;
        }

        public String backendRescuedChat() {
            return backendRescuedChat;
        }

        public String backendNoLobby() {
            return backendNoLobby;
        }

        public String maintenanceDrain() {
            return maintenanceDrain;
        }

        public boolean isProxyShutdownEnabled() {
            return enabled && !proxyShutdown.isEmpty();
        }

        public boolean isBackendRescuedChatEnabled() {
            return enabled && !backendRescuedChat.isEmpty();
        }

        public boolean isBackendNoLobbyEnabled() {
            return enabled && !backendNoLobby.isEmpty();
        }

        public boolean isMaintenanceDrainEnabled() {
            return enabled && !maintenanceDrain.isEmpty();
        }

        public static ShutdownMessagesConfig fromMap(Map<String, Object> map) {
            if (map == null) {
                return defaults();
            }
            boolean enabled = boolVal(map.get("enabled"), DEFAULT_ENABLED);
            boolean preserveCustom = boolVal(map.get("preserve-custom-reasons"), DEFAULT_PRESERVE_CUSTOM_REASONS);
            String networkName = map.containsKey("network-name")
                    ? stringVal(map.get("network-name"))
                    : DEFAULT_NETWORK_NAME;
            String proxyShutdown = templateVal(map, "proxy-shutdown", DEFAULT_PROXY_SHUTDOWN);
            String backendRescuedChat = templateVal(map, "backend-rescued-chat", DEFAULT_BACKEND_RESCUED_CHAT);
            String backendNoLobby = templateVal(map, "backend-no-lobby", DEFAULT_BACKEND_NO_LOBBY);
            String maintenanceDrain = templateVal(map, "maintenance-drain", DEFAULT_MAINTENANCE_DRAIN);
            return new ShutdownMessagesConfig(
                    enabled,
                    preserveCustom,
                    networkName,
                    proxyShutdown,
                    backendRescuedChat,
                    backendNoLobby,
                    maintenanceDrain);
        }

        private static String templateVal(Map<String, Object> map, String key, String defaultTemplate) {
            String toggleKey = key + "-enabled";
            if (map.containsKey(toggleKey) && !boolVal(map.get(toggleKey), true)) {
                return "";
            }
            if (!map.containsKey(key)) {
                return defaultTemplate;
            }
            Object raw = map.get(key);
            if (raw == null) {
                return "";
            }
            if (raw instanceof Boolean) {
                return ((Boolean) raw).booleanValue() ? defaultTemplate : "";
            }
            return Objects.toString(raw, "").trim();
        }
    }
}
