package com.aelion.aero.common.fleet;

import java.util.Locale;
import java.util.Objects;

/**
 * Thread-safe holder for plugin-reported local game state and joinability override.
 *
 * <p>Values are normalized (trimmed, uppercased, whitespace collapsed to {@code '_'}) and bounded
 * to {@value #MAX_STATE_LENGTH} characters. Change notifications fire only when the normalized
 * value actually changes.
 */
public final class LocalServerState {

    public static final int MAX_STATE_LENGTH = 32;
    public static final int MAX_METADATA_LENGTH = 64;

    private final Object lock = new Object();
    private volatile Boolean localJoinable;
    private volatile String customState;
    private volatile String gameGroup;
    private volatile String mapName;
    private volatile Runnable onChangeListener;

    public LocalServerState() {
        this(null);
    }

    public LocalServerState(Runnable onChangeListener) {
        this.onChangeListener = onChangeListener;
    }

    public void setOnChangeListener(Runnable onChangeListener) {
        this.onChangeListener = onChangeListener;
    }

    public Boolean localJoinable() {
        return localJoinable;
    }

    public String customState() {
        return customState;
    }

    public String gameGroup() {
        return gameGroup;
    }

    public String mapName() {
        return mapName;
    }

    /**
     * Atomically update game state, joinability, optional game group, and optional map name.
     * Fires {@code onChangeListener} at most once if any normalized field changed.
     *
     * @return {@code true} if any field changed
     */
    public boolean updateGameState(String rawGameState, boolean joinable, String rawGameGroup, String rawMapName) {
        String normState = normalizeState(rawGameState);
        Boolean nextJoinable = Boolean.valueOf(joinable);
        String normGroup = normalizeMetadata(rawGameGroup, MAX_METADATA_LENGTH);
        String normMap = normalizeMetadata(rawMapName, MAX_METADATA_LENGTH);
        boolean changed;
        synchronized (lock) {
            changed = !Objects.equals(customState, normState)
                    || !Objects.equals(localJoinable, nextJoinable)
                    || !Objects.equals(gameGroup, normGroup)
                    || !Objects.equals(mapName, normMap);
            customState = normState;
            localJoinable = nextJoinable;
            gameGroup = normGroup;
            mapName = normMap;
        }
        if (changed) {
            fireChanged();
        }
        return changed;
    }

    /**
     * Set manual joinability override.
     *
     * @return {@code true} if the value changed
     */
    public boolean setLocalJoinable(boolean joinable) {
        Boolean next = Boolean.valueOf(joinable);
        boolean changed;
        synchronized (lock) {
            changed = !Objects.equals(localJoinable, next);
            localJoinable = next;
        }
        if (changed) {
            fireChanged();
        }
        return changed;
    }

    /**
     * Clear manual joinability override (restoring default automatic capacity/drain checks).
     *
     * @return {@code true} if the value changed
     */
    public boolean clearLocalJoinable() {
        boolean changed;
        synchronized (lock) {
            changed = localJoinable != null;
            localJoinable = null;
        }
        if (changed) {
            fireChanged();
        }
        return changed;
    }

    /**
     * Set and normalize plugin-reported local game state. Blank or {@code null} clears it.
     *
     * @return {@code true} if the normalized state changed
     */
    public boolean setLocalState(String rawState) {
        String normalized = normalizeState(rawState);
        boolean changed;
        synchronized (lock) {
            changed = !Objects.equals(customState, normalized);
            customState = normalized;
        }
        if (changed) {
            fireChanged();
        }
        return changed;
    }

    /**
     * Clear any plugin-reported local game state.
     *
     * @return {@code true} if the state changed
     */
    public boolean clearLocalState() {
        return setLocalState(null);
    }

    /**
     * Compute effective joinability given active drain state and capacity.
     * Active drain always forces {@code false}; otherwise manual {@link #localJoinable()} wins when
     * non-null; otherwise automatic capacity check {@code maxPlayers <= 0 || currentPlayers < maxPlayers}.
     */
    public boolean effectiveJoinable(boolean draining, int currentPlayers, int maxPlayers) {
        if (draining) {
            return false;
        }
        Boolean override = localJoinable;
        if (override != null) {
            return override.booleanValue();
        }
        return maxPlayers <= 0 || currentPlayers < maxPlayers;
    }

    /**
     * Normalize a game state label: trim, uppercase, collapse whitespace to {@code '_'}, strip
     * unsafe characters outside {@code [A-Z0-9_.-]}, and cap length at {@value #MAX_STATE_LENGTH}.
     *
     * @return normalized label, or {@code null} if blank/empty
     */
    public static String normalizeState(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(Math.min(upper.length(), MAX_STATE_LENGTH));
        boolean lastUnderscore = false;
        for (int i = 0; i < upper.length() && sb.length() < MAX_STATE_LENGTH; i++) {
            char c = upper.charAt(i);
            if (Character.isWhitespace(c)) {
                if (sb.length() > 0 && !lastUnderscore) {
                    sb.append('_');
                    lastUnderscore = true;
                }
                continue;
            }
            if ((c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_'
                    || c == '-'
                    || c == '.') {
                sb.append(c);
                lastUnderscore = (c == '_');
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '_') {
            sb.setLength(sb.length() - 1);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /**
     * Sanitize optional game metadata ({@code gameGroup}, {@code mapName}): strips C0/DEL control
     * characters and legacy {@code §} formatting prefixes, collapses whitespace runs to a single
     * space, trims, and bounds to {@code maxLength} characters.
     *
     * @return sanitized value, or {@code null} if blank/empty
     */
    public static String normalizeMetadata(String raw, int maxLength) {
        if (raw == null || maxLength <= 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLength));
        boolean pendingSpace = false;
        int len = raw.length();
        for (int i = 0; i < len && sb.length() < maxLength; i++) {
            char c = raw.charAt(i);
            if (c == '§') {
                // Strip any consecutive '§' prefixes (including trailing stray '§') and the
                // single formatting code character following them.
                while (i + 1 < len && raw.charAt(i + 1) == '§') {
                    i++;
                }
                if (i + 1 < len) {
                    i++;
                }
                continue;
            }
            if (c == '<' || c == '>') {
                // Strip MiniMessage tag delimiters so metadata cannot smuggle formatting tags
                // into downstream signs/NPCs/scoreboards.
                continue;
            }
            if (c < 0x20 || c == 0x7F) {
                if (c == '\t' || c == '\n' || c == '\r') {
                    pendingSpace = sb.length() > 0;
                }
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (sb.length() > 0) {
                    pendingSpace = true;
                }
                continue;
            }
            if (pendingSpace) {
                if (sb.length() + 1 >= maxLength) {
                    break;
                }
                sb.append(' ');
                pendingSpace = false;
            }
            sb.append(c);
        }
        String result = sb.toString().trim();
        return result.isEmpty() ? null : result;
    }

    private void fireChanged() {
        Runnable listener = onChangeListener;
        if (listener != null) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // listener errors must not break plugin state calls
            }
        }
    }
}
