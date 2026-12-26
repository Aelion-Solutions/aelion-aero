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
        return fadeInMs == null ? DEFAULT_FADE_IN_MS : Math.max(0, fadeInMs.intValue());
    }

    public int effectiveStayMs() {
        return stayMs == null ? DEFAULT_STAY_MS : Math.max(0, stayMs.intValue());
    }

    public int effectiveFadeOutMs() {
        return fadeOutMs == null ? DEFAULT_FADE_OUT_MS : Math.max(0, fadeOutMs.intValue());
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
        if (parsed == Type.TITLE) {
            if (Strings.isBlank(message) && Strings.isBlank(subtitle)) {
                return "message or subtitle is required for title broadcast";
            }
        } else {
            if (Strings.isBlank(message)) {
                return "message is required";
            }
        }
        return null;
    }
}
