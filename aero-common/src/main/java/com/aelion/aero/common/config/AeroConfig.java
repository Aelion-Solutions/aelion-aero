package com.aelion.aero.common.config;

import com.aelion.aero.common.ControlApi;
import com.aelion.aero.common.util.Strings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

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
    private final MessagesConfig messages;

    public AeroConfig(String panelUrl, String serverId, String token, ControlConfig control) {
        this(panelUrl, serverId, token, false, control, ApiWhitelistConfig.disabled(), JoinQueueConfig.defaults(), MessagesConfig.defaults());
    }

    public AeroConfig(
            String panelUrl,
            String serverId,
            String token,
            boolean panelInsecureSsl,
            ControlConfig control
    ) {
        this(panelUrl, serverId, token, panelInsecureSsl, control, ApiWhitelistConfig.disabled(), JoinQueueConfig.defaults(), MessagesConfig.defaults());
    }

    public AeroConfig(
            String panelUrl,
            String serverId,
            String token,
            boolean panelInsecureSsl,
            ControlConfig control,
            ApiWhitelistConfig apiWhitelist
    ) {
        this(panelUrl, serverId, token, panelInsecureSsl, control, apiWhitelist, JoinQueueConfig.defaults(), MessagesConfig.defaults());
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
        this(panelUrl, serverId, token, panelInsecureSsl, control, apiWhitelist, joinQueue, MessagesConfig.defaults());
    }

    public AeroConfig(
            String panelUrl,
            String serverId,
            String token,
            boolean panelInsecureSsl,
            ControlConfig control,
            ApiWhitelistConfig apiWhitelist,
            JoinQueueConfig joinQueue,
            MessagesConfig messages
    ) {
        this.panelUrl = panelUrl == null ? "" : panelUrl.trim();
        this.serverId = serverId == null ? "" : serverId.trim();
        this.token = token == null ? "" : token.trim();
        this.panelInsecureSsl = panelInsecureSsl;
        this.control = control == null ? ControlConfig.disabled() : control;
        this.apiWhitelist = apiWhitelist == null ? ApiWhitelistConfig.disabled() : apiWhitelist;
        this.joinQueue = joinQueue == null ? JoinQueueConfig.defaults() : joinQueue;
        this.messages = messages == null ? MessagesConfig.defaults() : messages;
    }

    public static AeroConfig empty() {
        return new AeroConfig(
                "", "", "", false, ControlConfig.disabled(), ApiWhitelistConfig.disabled(), JoinQueueConfig.defaults(), MessagesConfig.defaults());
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

    public MessagesConfig messages() {
        return messages;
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
        MessagesConfig messages = MessagesConfig.defaults();
        Object msgObj = root.get("messages");
        if (msgObj instanceof Map) {
            messages = MessagesConfig.fromMap((Map<String, Object>) msgObj);
        }
        return new AeroConfig(panelUrl, serverId, token, panelInsecureSsl, control, apiWhitelist, joinQueue, messages);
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

        private final boolean enabled;
        private final int maxWaitSeconds;
        private final int maxQueueSize;
        private final int maxPerGroupSize;
        private final long actionbarIntervalMs;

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
            this.enabled = enabled;
            this.maxWaitSeconds = maxWaitSeconds < 1 ? 1 : maxWaitSeconds;
            this.maxQueueSize = maxQueueSize < 1 ? 1 : maxQueueSize;
            int clampedGroup = maxPerGroupSize < 1 ? 1 : maxPerGroupSize;
            this.maxPerGroupSize = Math.min(clampedGroup, this.maxQueueSize);
            this.actionbarIntervalMs = actionbarIntervalMs < 250L ? 250L : actionbarIntervalMs;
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
            return new JoinQueueConfig(enabled, maxWait, maxSize, maxPerGroup, intervalMs);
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
     * Configurable proxy shutdown, drain, and fallback-rescue messages ({@code messages} in
     * {@code config.yml}). Templates support MiniMessage formatting with unparsed placeholders:
     * {@code <server>}, {@code <target>}, {@code <group>}, {@code <target_group>},
     * {@code <reason>}, and {@code <network>}.
     */
    public static final class MessagesConfig {

        public static final String DEFAULT_NETWORK_NAME = "Aelion";
        public static final String DEFAULT_PROXY_SHUTDOWN =
                "<yellow><network> is restarting. Please reconnect shortly.</yellow>";
        public static final String DEFAULT_PROXY_DRAIN =
                "<yellow>This proxy is restarting. Please reconnect shortly.</yellow>";
        public static final String DEFAULT_BACKEND_DRAIN =
                "<yellow>That server is currently draining or in maintenance.</yellow>";
        public static final String DEFAULT_FALLBACK_RESCUE =
                "<yellow>Your server (<group>) went offline. Moved you to <target_group>.</yellow>";
        public static final String DEFAULT_NO_FALLBACK =
                "<red>Your server (<group>) went offline and no fallback lobby is available. Please reconnect shortly.</red>";

        private static final Pattern EPHEMERAL_SERVER_SUFFIX =
                Pattern.compile("-(?:[a-z0-9]{6,10}-(?:drain|heal|\\d+)|drain|heal|\\d+)$");

        private final String networkName;
        private final String proxyShutdown;
        private final String proxyDrain;
        private final String backendDrain;
        private final boolean fallbackRescueEnabled;
        private final String fallbackRescueMessage;
        private final boolean noFallbackEnabled;
        private final String noFallbackMessage;

        public MessagesConfig(
                String networkName,
                String proxyShutdown,
                String proxyDrain,
                String backendDrain,
                boolean fallbackRescueEnabled,
                String fallbackRescueMessage,
                boolean noFallbackEnabled,
                String noFallbackMessage
        ) {
            this.networkName = nonBlankOr(networkName, DEFAULT_NETWORK_NAME);
            this.proxyShutdown = nonBlankOr(proxyShutdown, DEFAULT_PROXY_SHUTDOWN);
            this.proxyDrain = nonBlankOr(proxyDrain, DEFAULT_PROXY_DRAIN);
            this.backendDrain = nonBlankOr(backendDrain, DEFAULT_BACKEND_DRAIN);
            this.fallbackRescueEnabled = fallbackRescueEnabled;
            this.fallbackRescueMessage = nonBlankOr(fallbackRescueMessage, DEFAULT_FALLBACK_RESCUE);
            this.noFallbackEnabled = noFallbackEnabled;
            this.noFallbackMessage = nonBlankOr(noFallbackMessage, DEFAULT_NO_FALLBACK);
        }

        public static MessagesConfig defaults() {
            return new MessagesConfig(
                    DEFAULT_NETWORK_NAME,
                    DEFAULT_PROXY_SHUTDOWN,
                    DEFAULT_PROXY_DRAIN,
                    DEFAULT_BACKEND_DRAIN,
                    true,
                    DEFAULT_FALLBACK_RESCUE,
                    true,
                    DEFAULT_NO_FALLBACK);
        }

        public String networkName() {
            return networkName;
        }

        public String proxyShutdown() {
            return proxyShutdown;
        }

        public String proxyDrain() {
            return proxyDrain;
        }

        public String backendDrain() {
            return backendDrain;
        }

        public boolean fallbackRescueEnabled() {
            return fallbackRescueEnabled;
        }

        public String fallbackRescueMessage() {
            return fallbackRescueMessage;
        }

        public boolean noFallbackEnabled() {
            return noFallbackEnabled;
        }

        public String noFallbackMessage() {
            return noFallbackMessage;
        }

        /**
         * Strip generated ephemeral instance suffixes (e.g. {@code lobby-my4mzlr3-1} ->
         * {@code lobby}, {@code solo-my5uoub5-drain} -> {@code solo}, {@code bedwars-4x2-2} ->
         * {@code bedwars-4x2}) for friendly {@code <group>} / {@code <target_group>} placeholders.
         */
        public static String friendlyGroupName(String serverName) {
            if (serverName == null) {
                return "";
            }
            String trimmed = serverName.trim();
            if (trimmed.isEmpty()) {
                return "";
            }
            String stripped = EPHEMERAL_SERVER_SUFFIX.matcher(trimmed).replaceFirst("");
            return stripped.isEmpty() ? trimmed : stripped;
        }

        private static String nonBlankOr(String value, String fallback) {
            if (value == null) {
                return fallback;
            }
            String trimmed = value.trim();
            return trimmed.isEmpty() ? fallback : trimmed;
        }

        @SuppressWarnings("unchecked")
        public static MessagesConfig fromMap(Map<String, Object> map) {
            if (map == null) {
                return defaults();
            }
            String networkName = stringVal(map.get("network-name"));
            String proxyShutdown = stringVal(map.get("proxy-shutdown"));
            String proxyDrain = stringVal(map.get("proxy-drain"));
            String backendDrain = stringVal(map.get("backend-drain"));
            boolean fallbackEnabled = true;
            String fallbackMsg = "";
            Object fbObj = map.get("fallback-rescue");
            if (fbObj instanceof Map) {
                Map<String, Object> fb = (Map<String, Object>) fbObj;
                fallbackEnabled = boolVal(fb.get("enabled"), true);
                fallbackMsg = stringVal(fb.get("message"));
            }
            boolean noFallbackEnabled = true;
            String noFallbackMsg = "";
            Object nfObj = map.get("no-fallback");
            if (nfObj instanceof Map) {
                Map<String, Object> nf = (Map<String, Object>) nfObj;
                noFallbackEnabled = boolVal(nf.get("enabled"), true);
                noFallbackMsg = stringVal(nf.get("message"));
            }
            return new MessagesConfig(
                    networkName,
                    proxyShutdown,
                    proxyDrain,
                    backendDrain,
                    fallbackEnabled,
                    fallbackMsg,
                    noFallbackEnabled,
                    noFallbackMsg);
        }
    }
}
