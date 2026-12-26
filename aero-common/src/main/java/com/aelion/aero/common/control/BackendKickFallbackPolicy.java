package com.aelion.aero.common.control;

import com.aelion.aero.common.util.Strings;
import java.util.Locale;

/**
 * Classifies backend disconnect / kick reasons on proxies to decide whether a player should be
 * redirected to a healthy fallback lobby instead of being disconnected from the network.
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

    private BackendKickFallbackPolicy() {
    }

    /**
     * Returns {@code true} when a kick reason represents an infrastructure / backend crash /
     * restart / drain event that should redirect the player to a healthy Aero lobby, and
     * {@code false} when it looks like a moderation or explicit policy kick/ban.
     */
    public static boolean shouldFallback(String plainReason) {
        if (Strings.isBlank(plainReason)) {
            return true;
        }
        String lower = plainReason.trim().toLowerCase(Locale.ROOT);
        for (String keyword : MODERATION_KEYWORDS) {
            if (lower.contains(keyword)) {
                return false;
            }
        }
        return true;
    }
}
