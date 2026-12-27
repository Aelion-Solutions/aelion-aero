package com.aelion.aero.common.util;

/**
 * Java 8-safe string and sanitization helpers (avoid {@code String#isBlank} from Java 11).
 */
public final class Strings {

    private Strings() {
    }

    public static boolean isBlank(String value) {
        if (value == null || value.isEmpty()) {
            return true;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isWhitespace(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    public static boolean isNotBlank(String value) {
        return !isBlank(value);
    }

    /**
     * Sanitize untrusted input before writing to logs: strips ANSI CSI/OSC escape sequences,
     * replaces CR/LF/control characters, and bounds length.
     */
    public static String sanitizeForLog(String value, int maxLen) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        int limit = maxLen <= 0 ? 256 : maxLen;
        StringBuilder sb = new StringBuilder(Math.min(value.length(), limit));
        int len = value.length();
        for (int i = 0; i < len && sb.length() < limit; i++) {
            char c = value.charAt(i);
            if (c == '\u001B') {
                // Skip ANSI CSI sequence: ESC [ ... final byte 0x40-0x7E
                if (i + 1 < len && value.charAt(i + 1) == '[') {
                    i += 2;
                    while (i < len) {
                        char seq = value.charAt(i);
                        if (seq >= 0x40 && seq <= 0x7E) {
                            break;
                        }
                        i++;
                    }
                }
                continue;
            }
            if (c == '\r' || c == '\n' || c == '\t') {
                sb.append(' ');
            } else if (c < 0x20 || c == 0x7F) {
                continue;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Sanitize an identifier or display label before embedding into legacy {@code §} chat lines:
     * strips legacy section-sign formatting sequences ({@code §x} and stray {@code §}), newlines,
     * and C0/DEL control characters, and caps length.
     */
    public static String sanitizePlainChat(String value, int maxLen) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        int limit = maxLen <= 0 ? 64 : maxLen;
        StringBuilder sb = new StringBuilder(Math.min(value.length(), limit));
        int len = value.length();
        for (int i = 0; i < len && sb.length() < limit; i++) {
            char c = value.charAt(i);
            if (c == '§') {
                if (i + 1 < len) {
                    i++;
                }
                continue;
            }
            if (c == '\r' || c == '\n' || c == '\t') {
                sb.append(' ');
                continue;
            }
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    /**
     * Sanitize a message body (e.g., kick/drain reason or MOTD): strips NUL/C0/DEL control chars
     * (optionally preserving {@code \n}) and caps length.
     */
    public static String sanitizeMessage(String value, int maxLen, boolean allowNewlines) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        int limit = maxLen <= 0 ? 512 : maxLen;
        StringBuilder sb = new StringBuilder(Math.min(value.length(), limit));
        int len = value.length();
        for (int i = 0; i < len && sb.length() < limit; i++) {
            char c = value.charAt(i);
            if (c == '\n') {
                if (allowNewlines) {
                    sb.append(c);
                } else {
                    sb.append(' ');
                }
                continue;
            }
            if (c == '\r') {
                continue;
            }
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
