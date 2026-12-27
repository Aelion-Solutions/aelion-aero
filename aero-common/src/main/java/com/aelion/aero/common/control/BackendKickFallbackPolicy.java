package com.aelion.aero.common.control;

import com.aelion.aero.common.util.Strings;
import java.util.Locale;

/**
 * Classifies backend disconnect / kick reasons on proxies to decide whether a player should be
 * redirected to a healthy fallback lobby instead of being disconnected from the network.
 *
 * <p>Uses an allowlist of known infrastructure/restart/drain disconnect signals (fail-closed /
 * default-disconnect) so explicit admin kicks, anti-cheat disconnects, and localized moderation
 * actions are never silently converted into lobby redirects.
 */
public final class BackendKickFallbackPolicy {

    private static final String[] MODERATION_KEYWORDS = {
            "banned",
            "you are banned",
            "ban ",
            " ban",
            "kicked by",
            "blacklisted",
            "not whitelisted",
            "whitelist",
            "unfair advantage",
            "cheating",
            "hacking",
            "rule violation",
            "muted",
            "staff",
            "moderator",
            "operator",
            "punished",
            "already connected"
    };

    private static final String[] INFRASTRUCTURE_KEYWORDS = {
            "server closed",
            "server is restarting",
            "server restarting",
            "this server is restarting",
            "server is shutting down",
            "server shutting down",
            "proxy is restarting",
            "server is draining",
            "server draining",
            "server went offline",
            "readtimeoutexception",
            "timed out",
            "connection reset",
            "broken pipe",
            "closedchannel",
            "end of stream",
            "lost connection"
    };

    private BackendKickFallbackPolicy() {
    }

    /**
     * Returns {@code true} when a kick reason represents an infrastructure / backend crash /
     * restart / drain event that should redirect the player to a healthy Aero lobby, and
     * {@code false} for explicit kicks, moderation, anti-cheat, or unknown custom reasons.
     */
    public static boolean shouldFallback(String plainReason) {
        return shouldFallback(plainReason, false);
    }

    /**
     * Same as {@link #shouldFallback(String)} with an explicit signal for whether the backend
     * is currently marked draining on the proxy.
     */
    public static boolean shouldFallback(String plainReason, boolean backendDraining) {
        if (Strings.isBlank(plainReason)) {
            return true;
        }
        String lower = plainReason.trim().toLowerCase(Locale.ROOT);
        for (String keyword : MODERATION_KEYWORDS) {
            if (lower.contains(keyword)) {
                return false;
            }
        }
        if (backendDraining) {
            return true;
        }
        for (String keyword : INFRASTRUCTURE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
