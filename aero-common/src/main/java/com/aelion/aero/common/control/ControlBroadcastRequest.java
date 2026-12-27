package com.aelion.aero.common.control;

import com.aelion.aero.common.util.Strings;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Request body for {@code POST /v1/broadcast}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class ControlBroadcastRequest {

    public static final int DEFAULT_FADE_IN_MS = 300;
    public static final int DEFAULT_STAY_MS = 2500;
    public static final int DEFAULT_FADE_OUT_MS = 500;
    public static final int MAX_TITLE_DURATION_MS = 60_000;
    public static final int MAX_CHAT_LENGTH = 2048;
    public static final int MAX_TITLE_LENGTH = 256;
    public static final int MAX_ACTIONBAR_LENGTH = 256;
    public static final int MAX_TARGET_PLAYERS = 1000;

    public enum Type {
        CHAT("chat"),
        TITLE("title"),
        ACTIONBAR("actionbar");

        private final String wire;

        Type(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        public static Type parse(String raw) {
            if (Strings.isBlank(raw)) {
                return CHAT;
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            if ("chat".equals(norm)) {
                return CHAT;
            }
            if ("title".equals(norm)) {
                return TITLE;
            }
            if ("actionbar".equals(norm) || "action_bar".equals(norm) || "action-bar".equals(norm)) {
                return ACTIONBAR;
            }
            return null;
        }
    }

    private String type;
    private String message;
    private String subtitle;
    private Integer fadeInMs;
    private Integer stayMs;
    private Integer fadeOutMs;
    private List<String> targetPlayers;

    public ControlBroadcastRequest() {
    }

    public static ControlBroadcastRequest chat(String message) {
        ControlBroadcastRequest req = new ControlBroadcastRequest();
        req.setType(Type.CHAT.wire());
        req.setMessage(message);
        return req;
    }

    public static ControlBroadcastRequest title(String title, String subtitle) {
        ControlBroadcastRequest req = new ControlBroadcastRequest();
        req.setType(Type.TITLE.wire());
        req.setMessage(title);
        req.setSubtitle(subtitle);
        return req;
    }

    public static ControlBroadcastRequest actionBar(String message) {
        ControlBroadcastRequest req = new ControlBroadcastRequest();
        req.setType(Type.ACTIONBAR.wire());
        req.setMessage(message);
        return req;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getSubtitle() {
        return subtitle;
    }

    public void setSubtitle(String subtitle) {
        this.subtitle = subtitle;
    }

    public Integer getFadeInMs() {
        return fadeInMs;
    }

    public void setFadeInMs(Integer fadeInMs) {
        this.fadeInMs = fadeInMs;
    }

    public Integer getStayMs() {
        return stayMs;
    }

    public void setStayMs(Integer stayMs) {
        this.stayMs = stayMs;
    }

    public Integer getFadeOutMs() {
        return fadeOutMs;
    }

    public void setFadeOutMs(Integer fadeOutMs) {
        this.fadeOutMs = fadeOutMs;
    }

    public List<String> getTargetPlayers() {
        return targetPlayers == null ? Collections.<String>emptyList() : targetPlayers;
    }

    public void setTargetPlayers(List<String> targetPlayers) {
        this.targetPlayers = targetPlayers == null ? null : new ArrayList<String>(targetPlayers);
    }

    public Type resolvedType() {
        return Type.parse(type);
    }

    public int effectiveFadeInMs() {
        return clampDuration(fadeInMs, DEFAULT_FADE_IN_MS);
    }

    public int effectiveStayMs() {
        return clampDuration(stayMs, DEFAULT_STAY_MS);
    }

    public int effectiveFadeOutMs() {
        return clampDuration(fadeOutMs, DEFAULT_FADE_OUT_MS);
    }

    private static int clampDuration(Integer value, int defaultVal) {
        if (value == null) {
            return defaultVal;
        }
        int v = value.intValue();
        if (v < 0) {
            return 0;
        }
        return Math.min(v, MAX_TITLE_DURATION_MS);
    }

    /**
     * Normalized lowercase target tokens (UUID strings or player names). Empty means global.
     */
    public Set<String> normalizedTargets() {
        if (targetPlayers == null || targetPlayers.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new HashSet<String>(targetPlayers.size());
        for (String raw : targetPlayers) {
            if (Strings.isNotBlank(raw)) {
                out.add(raw.trim().toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    public boolean isGlobal() {
        return normalizedTargets().isEmpty();
    }

    public boolean matchesTarget(UUID playerId, String playerName) {
        return matchesTarget(normalizedTargets(), playerId, playerName);
    }

    public static boolean matchesTarget(Set<String> normalizedTargets, UUID playerId, String playerName) {
        if (normalizedTargets == null || normalizedTargets.isEmpty()) {
            return true;
        }
        if (playerId != null && normalizedTargets.contains(playerId.toString().toLowerCase(Locale.ROOT))) {
            return true;
        }
        return Strings.isNotBlank(playerName)
                && normalizedTargets.contains(playerName.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Validate request fields. Returns {@code null} if valid, otherwise a human-readable error.
     */
    public String validate() {
        Type parsed = resolvedType();
        if (parsed == null) {
            return "invalid broadcast type (expected chat, title, or actionbar)";
        }
        if (targetPlayers != null && targetPlayers.size() > MAX_TARGET_PLAYERS) {
            return "targetPlayers exceeds maximum of " + MAX_TARGET_PLAYERS;
        }
        if (parsed == Type.TITLE) {
            if (Strings.isBlank(message) && Strings.isBlank(subtitle)) {
                return "message or subtitle is required for title broadcast";
            }
            if (message != null && message.length() > MAX_TITLE_LENGTH) {
                return "title message exceeds maximum length of " + MAX_TITLE_LENGTH;
            }
            if (subtitle != null && subtitle.length() > MAX_TITLE_LENGTH) {
                return "subtitle exceeds maximum length of " + MAX_TITLE_LENGTH;
            }
            if (hasDisallowedControlChars(message, false) || hasDisallowedControlChars(subtitle, false)) {
                return "title contains disallowed control characters";
            }
            String complexityErr = BroadcastText.validateMiniMessageComplexity(message);
            if (complexityErr != null) {
                return complexityErr;
            }
            String subComplexityErr = BroadcastText.validateMiniMessageComplexity(subtitle);
            if (subComplexityErr != null) {
                return subComplexityErr;
            }
        } else {
            if (Strings.isBlank(message)) {
                return "message is required";
            }
            int maxLen = parsed == Type.CHAT ? MAX_CHAT_LENGTH : MAX_ACTIONBAR_LENGTH;
            if (message.length() > maxLen) {
                return parsed.wire() + " message exceeds maximum length of " + maxLen;
            }
            if (hasDisallowedControlChars(message, parsed == Type.CHAT)) {
                return parsed.wire() + " message contains disallowed control characters";
            }
            String complexityErr = BroadcastText.validateMiniMessageComplexity(message);
            if (complexityErr != null) {
                return complexityErr;
            }
        }
        return null;
    }

    private static boolean hasDisallowedControlChars(String value, boolean allowNewlines) {
        if (value == null) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\n' && allowNewlines) {
                continue;
            }
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }
}
