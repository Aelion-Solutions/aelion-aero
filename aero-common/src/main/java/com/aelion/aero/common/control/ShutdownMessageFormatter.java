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

    private static final String PLACEHOLDER_SERVER = "<server>";
    private static final String PLACEHOLDER_TARGET = "<target>";
    private static final String PLACEHOLDER_REASON = "<reason>";
    private static final String PLACEHOLDER_NETWORK = "<network>";

    private ShutdownMessageFormatter() {
    }

    /**
     * Renders {@code template} into a safe MiniMessage string ready for deserialization by a
     * visual-only Adventure {@code MiniMessage} instance.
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
        String safeTemplate = BroadcastText.toSafeMiniMessage(normalizeEscapedNewlines(template));
        String safeServer = BroadcastText.escapeMiniMessageTags(nonNull(server));
        String safeTarget = BroadcastText.escapeMiniMessageTags(nonNull(target));
        String safeReason = BroadcastText.escapeMiniMessageTags(nonNull(reason));
        String safeNetwork = BroadcastText.escapeMiniMessageTags(nonNull(network));
        return replacePlaceholders(safeTemplate, safeServer, safeTarget, safeReason, safeNetwork);
    }

    /**
     * Renders {@code template} into legacy {@code §}-formatted text for platforms without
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
        String safeTemplate = BroadcastText.toSafeMiniMessage(normalizeEscapedNewlines(template));
        String safeServer = sanitizePlainValue(server);
        String safeTarget = sanitizePlainValue(target);
        String safeReason = sanitizePlainValue(reason);
        String safeNetwork = sanitizePlainValue(network);

        StringBuilder out = new StringBuilder(safeTemplate.length() + 32);
        int len = safeTemplate.length();
        int chunkStart = 0;
        int i = 0;
        while (i < len) {
            if (safeTemplate.charAt(i) == '<') {
                String replacement = matchPlaceholder(safeTemplate, i, safeServer, safeTarget, safeReason, safeNetwork);
                if (replacement != null) {
                    if (i > chunkStart) {
                        out.append(BroadcastText.toLegacySection(
                                safeTemplate.substring(chunkStart, i), supportsHex));
                    }
                    out.append(replacement);
                    i += matchedPlaceholderLength(safeTemplate, i);
                    chunkStart = i;
                    continue;
                }
            }
            i++;
        }
        if (chunkStart < len) {
            out.append(BroadcastText.toLegacySection(safeTemplate.substring(chunkStart), supportsHex));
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
        StringBuilder out = new StringBuilder(template.length() + 32);
        int len = template.length();
        int i = 0;
        while (i < len) {
            if (template.charAt(i) == '<') {
                String replacement = matchPlaceholder(template, i, server, target, reason, network);
                if (replacement != null) {
                    out.append(replacement);
                    i += matchedPlaceholderLength(template, i);
                    continue;
                }
            }
            out.append(template.charAt(i));
            i++;
        }
        return out.toString();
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
