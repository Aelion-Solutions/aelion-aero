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

    private final Object lock = new Object();
    private volatile Boolean localJoinable;
    private volatile String customState;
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
