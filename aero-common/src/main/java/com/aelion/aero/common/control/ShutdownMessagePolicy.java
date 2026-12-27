package com.aelion.aero.common.control;

import com.aelion.aero.common.config.AeroConfig;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Policy deciding whether a kick/disconnect/shutdown reason should be replaced with Aero's
 * configured shutdown message or preserved untouched.
 *
 * <p>When {@link AeroConfig.ShutdownMessagesConfig#preserveCustomReasons()} is {@code true}
 * (the default), ONLY empty/blank reasons or exact matches against standard vanilla/proxy
 * shutdown strings are eligible for replacement. Custom plugin kicks, bans, anti-cheat kicks,
 * and customized {@code spigot.yml} / {@code bukkit.yml} restart messages are always preserved
 * untouched.
 */
public final class ShutdownMessagePolicy {

    private static final Set<String> VANILLA_SHUTDOWN_REASONS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    "server closed",
                    "server is restarting",
                    "server restarting",
                    "server is shutting down",
                    "server shutting down",
                    "proxy is shutting down",
                    "proxy shutting down",
                    "proxy restarting",
                    "proxy is restarting",
                    "the server you were previously on went down",
                    "multiplayer.disconnect.server_shutdown",
                    "disconnect.closed"
            )));

    private ShutdownMessagePolicy() {
    }

    /**
     * Returns {@code true} only if {@code reason} is {@code null}, blank, or matches a standard
     * vanilla Minecraft / Spigot / Paper / Velocity / BungeeCord default shutdown or restart
     * message (ignoring surrounding whitespace, legacy color prefixes, and trailing period/exclamation).
     */
    public static boolean isVanillaShutdownReason(String reason) {
        if (reason == null) {
            return true;
        }
        String normalized = normalizeReason(reason);
        if (normalized.isEmpty()) {
            return true;
        }
        return VANILLA_SHUTDOWN_REASONS.contains(normalized);
    }

    /**
     * Returns {@code true} when Aero should replace {@code reason} with a configured shutdown
     * message under {@code config}.
     */
    public static boolean shouldReplaceReason(String reason, AeroConfig.ShutdownMessagesConfig config) {
        if (config == null || !config.enabled()) {
            return false;
        }
        if (!config.preserveCustomReasons()) {
            return true;
        }
        return isVanillaShutdownReason(reason);
    }

    /**
     * Strips legacy {@code §x} color codes and trims whitespace/trailing punctuation so vanilla
     * messages like {@code "§eServer is restarting."} normalize cleanly without matching custom
     * compound reasons like {@code "Server closed - You are banned"}.
     */
    static String normalizeReason(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        int len = raw.length();
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '§' && i + 1 < len) {
                char next = raw.charAt(i + 1);
                // Bungee hex sequence §x§R§R§G§G§B§B
                if ((next == 'x' || next == 'X') && i + 13 < len) {
                    i += 13;
                    continue;
                }
                i++;
                continue;
            }
            sb.append(c);
        }
        String s = sb.toString().trim();
        while (!s.isEmpty()) {
            char last = s.charAt(s.length() - 1);
            if (last == '.' || last == '!') {
                s = s.substring(0, s.length() - 1).trim();
            } else {
                break;
            }
        }
        return s.toLowerCase(Locale.ROOT);
    }
}
