package com.aelion.aero.common.control;

/**
 * Safely renders configured shutdown and lobby-rescue templates with dynamic placeholders
 * ({@code <server>}, {@code <target>}, {@code <reason>}, {@code <network>}).
 *
 * <p>Templates are first sanitized with {@link BroadcastText#toSafeMiniMessage(String)} to strip
 * interactive/dangerous MiniMessage tags ({@code <click>}, {@code <hover>}, etc.). Dynamic
 * placeholder values are strictly escaped ({@link BroadcastText#escapeMiniMessageTags(String)} for
 * Adventure MiniMessage, or plain-text sanitized for legacy {@code §} platforms) so untrusted
 * server names or kick reasons can never inject MiniMessage tags or formatting codes.
 */
public final class ShutdownMessageFormatter {

    /** Maximum accepted raw template length before truncation. */
    public static final int MAX_TEMPLATE_LENGTH = 2048;
    /** Maximum accepted length per dynamic placeholder value before escaping/insertion. */
    public static final int MAX_PLACEHOLDER_LENGTH = 256;
    /** Maximum rendered output length to prevent oversized Minecraft packet crashes. */
    public static final int MAX_RENDERED_LENGTH = 4096;

    private static final String PLACEHOLDER_SERVER = "<server>";
    private static final String PLACEHOLDER_TARGET = "<target>";
    private static final String PLACEHOLDER_REASON = "<reason>";
    private static final String PLACEHOLDER_NETWORK = "<network>";

    private ShutdownMessageFormatter() {
    }

    /**
     * Renders {@code template} into a safe, length-bounded MiniMessage string ready for
     * deserialization by a visual-only Adventure {@code MiniMessage} instance.
     */
    public static String formatMiniMessage(
            String template,
            String server,
            String target,
            String reason,
            String network
    ) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        String boundedTemplate = truncate(normalizeEscapedNewlines(template), MAX_TEMPLATE_LENGTH);
        String safeTemplate = BroadcastText.toSafeMiniMessage(boundedTemplate);
        String safeServer = BroadcastText.escapeMiniMessageTags(truncate(nonNull(server), MAX_PLACEHOLDER_LENGTH));
        String safeTarget = BroadcastText.escapeMiniMessageTags(truncate(nonNull(target), MAX_PLACEHOLDER_LENGTH));
        String safeReason = BroadcastText.escapeMiniMessageTags(truncate(nonNull(reason), MAX_PLACEHOLDER_LENGTH));
        String safeNetwork = BroadcastText.escapeMiniMessageTags(truncate(nonNull(network), MAX_PLACEHOLDER_LENGTH));
        return replacePlaceholders(safeTemplate, safeServer, safeTarget, safeReason, safeNetwork);
    }

    /**
     * Renders {@code template} into bounded legacy {@code §}-formatted text for platforms without
     * Adventure MiniMessage (BungeeCord, Bukkit 1.8–1.16). Placeholder values are inserted verbatim
     * as sanitized plain text (control chars and legacy {@code §} codes stripped) without ever
     * being interpreted as MiniMessage or legacy color tags.
     */
    public static String formatLegacy(
            String template,
            String server,
            String target,
            String reason,
            String network,
            boolean supportsHex
    ) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        String boundedTemplate = truncate(normalizeEscapedNewlines(template), MAX_TEMPLATE_LENGTH);
        String safeTemplate = BroadcastText.toSafeMiniMessage(boundedTemplate);
        String safeServer = sanitizePlainValue(truncate(nonNull(server), MAX_PLACEHOLDER_LENGTH));
        String safeTarget = sanitizePlainValue(truncate(nonNull(target), MAX_PLACEHOLDER_LENGTH));
        String safeReason = sanitizePlainValue(truncate(nonNull(reason), MAX_PLACEHOLDER_LENGTH));
        String safeNetwork = sanitizePlainValue(truncate(nonNull(network), MAX_PLACEHOLDER_LENGTH));

        StringBuilder out = new StringBuilder(Math.min(safeTemplate.length() + 32, MAX_RENDERED_LENGTH));
        int len = safeTemplate.length();
        int chunkStart = 0;
        int i = 0;
        while (i < len && out.length() < MAX_RENDERED_LENGTH) {
            if (safeTemplate.charAt(i) == '<') {
                String replacement = matchPlaceholder(safeTemplate, i, safeServer, safeTarget, safeReason, safeNetwork);
                if (replacement != null) {
                    if (i > chunkStart) {
                        appendBounded(out, BroadcastText.toLegacySection(
                                safeTemplate.substring(chunkStart, i), supportsHex), MAX_RENDERED_LENGTH);
                    }
                    appendBounded(out, replacement, MAX_RENDERED_LENGTH);
                    i += matchedPlaceholderLength(safeTemplate, i);
                    chunkStart = i;
                    continue;
                }
            }
            i++;
        }
        if (chunkStart < len && out.length() < MAX_RENDERED_LENGTH) {
            appendBounded(out, BroadcastText.toLegacySection(safeTemplate.substring(chunkStart), supportsHex),
                    MAX_RENDERED_LENGTH);
        }
        // Never leave a dangling section sign after truncation.
        while (out.length() > 0 && out.charAt(out.length() - 1) == '§') {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    private static String replacePlaceholders(
            String template,
            String server,
            String target,
            String reason,
            String network
    ) {
        StringBuilder out = new StringBuilder(Math.min(template.length() + 32, MAX_RENDERED_LENGTH));
        int len = template.length();
        int i = 0;
        while (i < len && out.length() < MAX_RENDERED_LENGTH) {
            if (template.charAt(i) == '<') {
                String replacement = matchPlaceholder(template, i, server, target, reason, network);
                if (replacement != null) {
                    // If the preceding template text ends with an odd run of backslashes (e.g.
                    // "Err \<reason>"), pair the trailing backslash so it cannot combine with
                    // a leading "\<" in the escaped placeholder to unescape a live MiniMessage tag.
                    if (hasOddTrailingBackslashes(out) && out.length() < MAX_RENDERED_LENGTH) {
                        out.append('\\');
                    }
                    appendBoundedMiniMessage(out, replacement, MAX_RENDERED_LENGTH);
                    i += matchedPlaceholderLength(template, i);
                    continue;
                }
            }
            out.append(template.charAt(i));
            i++;
        }
        // Avoid leaving an unpaired trailing backslash at the truncation boundary.
        if (hasOddTrailingBackslashes(out)) {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    private static boolean hasOddTrailingBackslashes(StringBuilder sb) {
        int count = 0;
        for (int idx = sb.length() - 1; idx >= 0 && sb.charAt(idx) == '\\'; idx--) {
            count++;
        }
        return (count & 1) != 0;
    }

    private static void appendBounded(StringBuilder out, String text, int limit) {
        if (text == null || text.isEmpty() || out.length() >= limit) {
            return;
        }
        int remaining = limit - out.length();
        if (text.length() <= remaining) {
            out.append(text);
        } else {
            out.append(text, 0, remaining);
        }
    }

    private static void appendBoundedMiniMessage(StringBuilder out, String escapedText, int limit) {
        appendBounded(out, escapedText, limit);
        if (hasOddTrailingBackslashes(out)) {
            out.setLength(out.length() - 1);
        }
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value == null ? "" : value;
        }
        return value.substring(0, maxLength);
    }

    private static String matchPlaceholder(
            String s,
            int index,
            String server,
            String target,
            String reason,
            String network
    ) {
        if (s.regionMatches(true, index, PLACEHOLDER_SERVER, 0, PLACEHOLDER_SERVER.length())) {
            return server;
        }
        if (s.regionMatches(true, index, PLACEHOLDER_TARGET, 0, PLACEHOLDER_TARGET.length())) {
            return target;
        }
        if (s.regionMatches(true, index, PLACEHOLDER_REASON, 0, PLACEHOLDER_REASON.length())) {
            return reason;
        }
        if (s.regionMatches(true, index, PLACEHOLDER_NETWORK, 0, PLACEHOLDER_NETWORK.length())) {
            return network;
        }
        return null;
    }

    private static int matchedPlaceholderLength(String s, int index) {
        if (s.regionMatches(true, index, PLACEHOLDER_SERVER, 0, PLACEHOLDER_SERVER.length())) {
            return PLACEHOLDER_SERVER.length();
        }
        if (s.regionMatches(true, index, PLACEHOLDER_TARGET, 0, PLACEHOLDER_TARGET.length())) {
            return PLACEHOLDER_TARGET.length();
        }
        if (s.regionMatches(true, index, PLACEHOLDER_REASON, 0, PLACEHOLDER_REASON.length())) {
            return PLACEHOLDER_REASON.length();
        }
        if (s.regionMatches(true, index, PLACEHOLDER_NETWORK, 0, PLACEHOLDER_NETWORK.length())) {
            return PLACEHOLDER_NETWORK.length();
        }
        return 0;
    }

    private static String normalizeEscapedNewlines(String input) {
        if (input.indexOf('\\') < 0) {
            return input;
        }
        return input.replace("\\n", "\n");
    }

    private static String sanitizePlainValue(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '§') {
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
