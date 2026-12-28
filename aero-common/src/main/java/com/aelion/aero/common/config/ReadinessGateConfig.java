package com.aelion.aero.common.config;

import com.aelion.aero.common.control.BroadcastText;
import com.aelion.aero.common.util.Strings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable configuration for the fail-closed startup readiness gate
 * ({@code readiness-gate} in {@code config.yml} or {@code readinessGate} /
 * {@code readiness-gate} in Panel-injected {@code aero.ae} / {@code .aelion-aero.ae}).
 */
public final class ReadinessGateConfig {

    public static final boolean DEFAULT_ENABLED = false;
    public static final int MIN_TIMEOUT_SECONDS = 5;
    public static final int MAX_TIMEOUT_SECONDS = 600;
    public static final int DEFAULT_TIMEOUT_SECONDS = 60;
    public static final int MAX_REQUIRED_PLUGINS = 64;
    public static final int MAX_REQUIRED_SIGNALS = 64;
    public static final int MAX_NAME_LENGTH = 128;
    public static final int MAX_KICK_MESSAGE_LENGTH = 1024;
    public static final ActionOnFailure DEFAULT_ACTION_ON_FAILURE = ActionOnFailure.SHUTDOWN;
    public static final boolean DEFAULT_BLOCK_LOGINS_UNTIL_READY = true;
    public static final String DEFAULT_UNREADY_KICK_MESSAGE =
            "<red>This server is still starting up. Please try again in a moment.";
    public static final String DEFAULT_FAILED_KICK_MESSAGE =
            "<red>This server failed startup checks and is unavailable.";

    public enum ActionOnFailure {
        SHUTDOWN,
        BLOCK;

        public static ActionOnFailure parse(String raw) {
            if (raw == null) {
                return DEFAULT_ACTION_ON_FAILURE;
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            if ("block".equals(norm)) {
                return BLOCK;
            }
            return SHUTDOWN;
        }
    }

    private final boolean enabled;
    private final List<String> requiredPlugins;
    private final List<String> requireSignals;
    private final int timeoutSeconds;
    private final ActionOnFailure actionOnFailure;
    private final boolean blockLoginsUntilReady;
    private final String unreadyKickMessage;
    private final String failedKickMessage;

    public ReadinessGateConfig(
            boolean enabled,
            List<String> requiredPlugins,
            List<String> requireSignals,
            int timeoutSeconds,
            ActionOnFailure actionOnFailure,
            boolean blockLoginsUntilReady,
            String unreadyKickMessage,
            String failedKickMessage
    ) {
        this(
                enabled,
                requiredPlugins,
                MAX_REQUIRED_PLUGINS,
                requireSignals,
                timeoutSeconds,
                actionOnFailure,
                blockLoginsUntilReady,
                unreadyKickMessage,
                failedKickMessage);
    }

    private ReadinessGateConfig(
            boolean enabled,
            List<String> requiredPlugins,
            int maxRequiredPlugins,
            List<String> requireSignals,
            int timeoutSeconds,
            ActionOnFailure actionOnFailure,
            boolean blockLoginsUntilReady,
            String unreadyKickMessage,
            String failedKickMessage
    ) {
        this.enabled = enabled;
        this.requiredPlugins = sanitizeNames(requiredPlugins, maxRequiredPlugins);
        this.requireSignals = sanitizeNames(requireSignals, MAX_REQUIRED_SIGNALS);
        this.timeoutSeconds = clampTimeout(timeoutSeconds);
        this.actionOnFailure = actionOnFailure == null ? DEFAULT_ACTION_ON_FAILURE : actionOnFailure;
        this.blockLoginsUntilReady = blockLoginsUntilReady;
        this.unreadyKickMessage = sanitizeKickMessage(unreadyKickMessage, DEFAULT_UNREADY_KICK_MESSAGE);
        this.failedKickMessage = sanitizeKickMessage(failedKickMessage, DEFAULT_FAILED_KICK_MESSAGE);
    }

    public static ReadinessGateConfig defaults() {
        return new ReadinessGateConfig(
                DEFAULT_ENABLED,
                Collections.<String>emptyList(),
                Collections.<String>emptyList(),
                DEFAULT_TIMEOUT_SECONDS,
                DEFAULT_ACTION_ON_FAILURE,
                DEFAULT_BLOCK_LOGINS_UNTIL_READY,
                DEFAULT_UNREADY_KICK_MESSAGE,
                DEFAULT_FAILED_KICK_MESSAGE);
    }

    public static ReadinessGateConfig disabled() {
        return defaults();
    }

    /**
     * This gate, waiting for required modules too. If it was off, it now waits for the modules only.
     *
     * @param modules names from {@code ModuleManager.required()}
     */
    public ReadinessGateConfig withRequiredModules(Collection<String> modules) {
        if (modules.isEmpty()) {
            return this;
        }
        List<String> required = new ArrayList<String>(modules);
        if (enabled) {
            required.addAll(requiredPlugins);
        }
        return new ReadinessGateConfig(
                true,
                required,
                required.size(),
                enabled ? requireSignals : Collections.<String>emptyList(),
                timeoutSeconds,
                actionOnFailure,
                blockLoginsUntilReady,
                unreadyKickMessage,
                failedKickMessage);
    }

    public boolean enabled() {
        return enabled;
    }

    public List<String> requiredPlugins() {
        return requiredPlugins;
    }

    public List<String> requireSignals() {
        return requireSignals;
    }

    public int timeoutSeconds() {
        return timeoutSeconds;
    }

    public ActionOnFailure actionOnFailure() {
        return actionOnFailure;
    }

    public boolean blockLoginsUntilReady() {
        return blockLoginsUntilReady;
    }

    public String unreadyKickMessage() {
        return unreadyKickMessage;
    }

    public String failedKickMessage() {
        return failedKickMessage;
    }

    /**
     * Parses a {@link ReadinessGateConfig} from either kebab-case YAML or camelCase JSON maps.
     */
    public static ReadinessGateConfig fromMap(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return defaults();
        }
        Map<String, Object> norm = normalizeMapKeys(raw);
        boolean enabled = boolVal(norm.get("enabled"), DEFAULT_ENABLED);
        List<String> requiredPlugins = stringList(norm.get("required-plugins"));
        List<String> requireSignals = stringList(norm.get("require-signals"));
        int timeoutSeconds = intVal(norm.get("timeout-seconds"), DEFAULT_TIMEOUT_SECONDS);
        ActionOnFailure action = ActionOnFailure.parse(stringVal(norm.get("action-on-failure")));
        boolean blockLogins = boolVal(norm.get("block-logins-until-ready"), DEFAULT_BLOCK_LOGINS_UNTIL_READY);
        String unreadyKick = norm.containsKey("unready-kick-message")
                ? stringVal(norm.get("unready-kick-message"))
                : DEFAULT_UNREADY_KICK_MESSAGE;
        String failedKick = norm.containsKey("failed-kick-message")
                ? stringVal(norm.get("failed-kick-message"))
                : DEFAULT_FAILED_KICK_MESSAGE;
        return new ReadinessGateConfig(
                enabled,
                requiredPlugins,
                requireSignals,
                timeoutSeconds,
                action,
                blockLogins,
                unreadyKick,
                failedKick);
    }

    /**
     * Field-level merge of two raw readiness-gate maps (normalizing camelCase and kebab-case keys
     * so local {@code config.yml} overrides individual Panel sidecar fields cleanly).
     */
    public static Map<String, Object> mergeMaps(Map<String, Object> base, Map<String, Object> overlay) {
        Map<String, Object> merged = new LinkedHashMap<String, Object>();
        if (base != null) {
            merged.putAll(normalizeMapKeys(base));
        }
        if (overlay != null) {
            merged.putAll(normalizeMapKeys(overlay));
        }
        return merged;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> extractRawSection(Map<String, Object> root) {
        if (root == null) {
            return null;
        }
        Object kebab = root.get("readiness-gate");
        if (kebab instanceof Map) {
            return (Map<String, Object>) kebab;
        }
        Object camel = root.get("readinessGate");
        if (camel instanceof Map) {
            return (Map<String, Object>) camel;
        }
        Object snake = root.get("readiness_gate");
        if (snake instanceof Map) {
            return (Map<String, Object>) snake;
        }
        return null;
    }

    static Map<String, Object> normalizeMapKeys(Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (raw == null) {
            return out;
        }
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String canonical = canonicalKey(entry.getKey());
            if (canonical != null) {
                out.put(canonical, entry.getValue());
            }
        }
        return out;
    }

    private static String canonicalKey(String rawKey) {
        String k = rawKey.trim();
        if (k.isEmpty()) {
            return null;
        }
        if ("enabled".equalsIgnoreCase(k)) {
            return "enabled";
        }
        if ("required-plugins".equalsIgnoreCase(k)
                || "requiredPlugins".equalsIgnoreCase(k)
                || "required_plugins".equalsIgnoreCase(k)) {
            return "required-plugins";
        }
        if ("require-signals".equalsIgnoreCase(k)
                || "requireSignals".equalsIgnoreCase(k)
                || "require_signals".equalsIgnoreCase(k)
                || "required-signals".equalsIgnoreCase(k)
                || "requiredSignals".equalsIgnoreCase(k)
                || "required_signals".equalsIgnoreCase(k)) {
            return "require-signals";
        }
        if ("timeout-seconds".equalsIgnoreCase(k)
                || "timeoutSeconds".equalsIgnoreCase(k)
                || "timeout_seconds".equalsIgnoreCase(k)) {
            return "timeout-seconds";
        }
        if ("action-on-failure".equalsIgnoreCase(k)
                || "actionOnFailure".equalsIgnoreCase(k)
                || "action_on_failure".equalsIgnoreCase(k)) {
            return "action-on-failure";
        }
        if ("block-logins-until-ready".equalsIgnoreCase(k)
                || "blockLoginsUntilReady".equalsIgnoreCase(k)
                || "block_logins_until_ready".equalsIgnoreCase(k)) {
            return "block-logins-until-ready";
        }
        if ("unready-kick-message".equalsIgnoreCase(k)
                || "unreadyKickMessage".equalsIgnoreCase(k)
                || "unready_kick_message".equalsIgnoreCase(k)) {
            return "unready-kick-message";
        }
        if ("failed-kick-message".equalsIgnoreCase(k)
                || "failedKickMessage".equalsIgnoreCase(k)
                || "failed_kick_message".equalsIgnoreCase(k)) {
            return "failed-kick-message";
        }
        return null;
    }

    private static int clampTimeout(int seconds) {
        if (seconds < MIN_TIMEOUT_SECONDS) {
            return MIN_TIMEOUT_SECONDS;
        }
        if (seconds > MAX_TIMEOUT_SECONDS) {
            return MAX_TIMEOUT_SECONDS;
        }
        return seconds;
    }

    private static List<String> sanitizeNames(List<String> raw, int maxEntries) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>();
        Set<String> seenLower = new LinkedHashSet<String>();
        for (String item : raw) {
            if (out.size() >= maxEntries) {
                break;
            }
            String cleaned = sanitizeName(item);
            if (cleaned == null) {
                continue;
            }
            String key = cleaned.toLowerCase(Locale.ROOT);
            if (seenLower.add(key)) {
                out.add(cleaned);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public static String sanitizeName(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_NAME_LENGTH));
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            sb.append(c);
        }
        String trimmed = sb.toString().trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_NAME_LENGTH) {
            trimmed = trimmed.substring(0, MAX_NAME_LENGTH).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String sanitizeKickMessage(String raw, String defaultMsg) {
        if (Strings.isBlank(raw)) {
            return defaultMsg;
        }
        String normalized = raw.trim().replace("\\n", "\n");
        if (normalized.length() > MAX_KICK_MESSAGE_LENGTH) {
            normalized = normalized.substring(0, MAX_KICK_MESSAGE_LENGTH);
        }
        String safe = BroadcastText.toSafeMiniMessage(normalized).trim();
        return Strings.isBlank(safe) ? defaultMsg : safe;
    }

    private static String stringVal(Object value) {
        return value == null ? "" : Objects.toString(value, "").trim();
    }

    private static boolean boolVal(Object value, boolean defaultValue) {
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        if (value == null) {
            return defaultValue;
        }
        String s = Objects.toString(value, "").trim();
        if ("true".equalsIgnoreCase(s)) {
            return true;
        }
        if ("false".equalsIgnoreCase(s)) {
            return false;
        }
        return defaultValue;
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

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ReadinessGateConfig)) {
            return false;
        }
        ReadinessGateConfig that = (ReadinessGateConfig) o;
        return enabled == that.enabled
                && timeoutSeconds == that.timeoutSeconds
                && blockLoginsUntilReady == that.blockLoginsUntilReady
                && requiredPlugins.equals(that.requiredPlugins)
                && requireSignals.equals(that.requireSignals)
                && actionOnFailure == that.actionOnFailure
                && unreadyKickMessage.equals(that.unreadyKickMessage)
                && failedKickMessage.equals(that.failedKickMessage);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                enabled,
                requiredPlugins,
                requireSignals,
                timeoutSeconds,
                actionOnFailure,
                blockLoginsUntilReady,
                unreadyKickMessage,
                failedKickMessage);
    }
}
