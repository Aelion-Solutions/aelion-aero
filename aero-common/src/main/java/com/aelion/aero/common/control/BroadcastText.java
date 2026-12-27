package com.aelion.aero.common.control;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java MiniMessage / legacy ({@code &} / {@code §}) formatting converter used across
 * Velocity, Bungee, Paper, and legacy Bukkit 1.8–1.16 without requiring Adventure at compile time.
 */
public final class BroadcastText {

    /** Maximum MiniMessage tag tokens accepted before complexity capping/rejection. */
    public static final int MAX_MINIMESSAGE_TAGS = 64;
    /** Maximum MiniMessage tag nesting depth accepted before complexity capping/rejection. */
    public static final int MAX_MINIMESSAGE_NESTING = 16;
    private static final int MAX_STRIP_PASSES = 16;

    private static final Map<String, String> TAG_TO_LEGACY = new HashMap<String, String>();
    private static final Set<String> DISALLOWED_MINI_TAGS = new HashSet<String>(Arrays.asList(
            "click",
            "hover",
            "insertion",
            "insert",
            "selector",
            "sel",
            "nbt",
            "data",
            "score",
            "font",
            "key",
            "keybind",
            "lang",
            "tr",
            "translate",
            "translatable",
            "lang_or",
            "tr_or",
            "translate_or",
            "head",
            "sprite"
    ));

    static {
        TAG_TO_LEGACY.put("black", "§0");
        TAG_TO_LEGACY.put("dark_blue", "§1");
        TAG_TO_LEGACY.put("dark_green", "§2");
        TAG_TO_LEGACY.put("dark_aqua", "§3");
        TAG_TO_LEGACY.put("dark_red", "§4");
        TAG_TO_LEGACY.put("dark_purple", "§5");
        TAG_TO_LEGACY.put("gold", "§6");
        TAG_TO_LEGACY.put("gray", "§7");
        TAG_TO_LEGACY.put("grey", "§7");
        TAG_TO_LEGACY.put("dark_gray", "§8");
        TAG_TO_LEGACY.put("dark_grey", "§8");
        TAG_TO_LEGACY.put("blue", "§9");
        TAG_TO_LEGACY.put("green", "§a");
        TAG_TO_LEGACY.put("aqua", "§b");
        TAG_TO_LEGACY.put("red", "§c");
        TAG_TO_LEGACY.put("light_purple", "§d");
        TAG_TO_LEGACY.put("yellow", "§e");
        TAG_TO_LEGACY.put("white", "§f");
        TAG_TO_LEGACY.put("obfuscated", "§k");
        TAG_TO_LEGACY.put("obf", "§k");
        TAG_TO_LEGACY.put("bold", "§l");
        TAG_TO_LEGACY.put("b", "§l");
        TAG_TO_LEGACY.put("strikethrough", "§m");
        TAG_TO_LEGACY.put("st", "§m");
        TAG_TO_LEGACY.put("underlined", "§n");
        TAG_TO_LEGACY.put("u", "§n");
        TAG_TO_LEGACY.put("italic", "§o");
        TAG_TO_LEGACY.put("i", "§o");
        TAG_TO_LEGACY.put("em", "§o");
        TAG_TO_LEGACY.put("reset", "§r");
    }

    private BroadcastText() {
    }

    /**
     * Converts legacy codes to MiniMessage, iteratively strips interactive / unsafe MiniMessage
     * tags ({@code <click>}, {@code <hover>}, {@code <insertion>}, {@code <selector>},
     * {@code <nbt>}, {@code <score>}, {@code <font>}, {@code <keybind>}, {@code <translatable>})
     * and C0 control characters, and caps MiniMessage tag count and nesting depth so broadcast
     * messages cannot inject commands, phishing URLs, selectors, or parser DoS payloads.
     */
    public static String toSafeMiniMessage(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String stripped = stripUnsafeMiniMessageTags(toMiniMessage(input));
        return capMiniMessageComplexity(stripped, MAX_MINIMESSAGE_TAGS, MAX_MINIMESSAGE_NESTING);
    }

    /**
     * Escapes untrusted dynamic placeholder text for safe embedding inside a MiniMessage string,
     * matching Adventure {@code MiniMessage#escapeTags} semantics ({@code \} -> {@code \\},
     * {@code <} -> {@code \<}) while stripping C0/DEL control characters.
     */
    public static String escapeMiniMessageTags(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(input.length() + 8);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            if (c == '\\' || c == '<') {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * Validates that {@code input} does not exceed MiniMessage tag count ({@value #MAX_MINIMESSAGE_TAGS})
     * or nesting depth ({@value #MAX_MINIMESSAGE_NESTING}). Returns {@code null} when within limits,
     * otherwise a human-readable validation error.
     */
    public static String validateMiniMessageComplexity(String input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        String stripped = stripUnsafeMiniMessageTags(toMiniMessage(input));
        int len = stripped.length();
        int totalTags = 0;
        int depth = 0;
        int trailingBackslashes = 0;
        for (int i = 0; i < len; i++) {
            char c = stripped.charAt(i);
            if (c == '\\') {
                trailingBackslashes++;
                continue;
            }
            boolean escaped = (trailingBackslashes & 1) != 0;
            trailingBackslashes = 0;
            if (c == '<' && !escaped) {
                int close = findTagClose(stripped, i + 1);
                if (close > i + 1) {
                    String inner = stripped.substring(i + 1, close).trim();
                    if (looksLikeMiniTag(inner)) {
                        totalTags++;
                        if (totalTags > MAX_MINIMESSAGE_TAGS) {
                            return "message exceeds maximum MiniMessage tag count (" + MAX_MINIMESSAGE_TAGS + ")";
                        }
                        depth = nextNestingDepth(depth, inner);
                        if (depth > MAX_MINIMESSAGE_NESTING) {
                            return "message exceeds maximum MiniMessage nesting depth ("
                                    + MAX_MINIMESSAGE_NESTING + ")";
                        }
                        i = close;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Strips disallowed interactive/dangerous MiniMessage tags iteratively to a fixed point so
     * nested disallowed tags (e.g. {@code <cl<hover>ick:...>}) cannot reassemble an outer
     * disallowed tag. Fails safe by escaping all remaining tags if convergence is not reached
     * within {@value #MAX_STRIP_PASSES} passes.
     */
    public static String stripUnsafeMiniMessageTags(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String current = input;
        for (int pass = 0; pass < MAX_STRIP_PASSES; pass++) {
            String next = stripUnsafeMiniMessageTagsOnce(current);
            if (next.equals(current)) {
                return next;
            }
            current = next;
        }
        return escapeMiniMessageTags(current);
    }

    private static String stripUnsafeMiniMessageTagsOnce(String input) {
        StringBuilder out = new StringBuilder(input.length());
        int len = input.length();
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (c < 0x20 && c != '\n') {
                continue;
            }
            if (c == 0x7F) {
                continue;
            }
            if (c == '<') {
                int close = findTagClose(input, i + 1);
                if (close > i + 1) {
                    String inner = input.substring(i + 1, close).trim();
                    if (isDisallowedMiniTag(inner)) {
                        i = close;
                        continue;
                    }
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * Strips MiniMessage tags that exceed {@code maxTags} or {@code maxDepth} while keeping
     * literal text intact, preventing deeply nested MiniMessage parser exhaustion.
     */
    static String capMiniMessageComplexity(String input, int maxTags, int maxDepth) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        int tagLimit = Math.max(0, maxTags);
        int depthLimit = Math.max(0, maxDepth);
        StringBuilder out = new StringBuilder(input.length());
        int len = input.length();
        int totalTags = 0;
        int depth = 0;
        int trailingBackslashes = 0;
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (c == '\\') {
                trailingBackslashes++;
                out.append(c);
                continue;
            }
            boolean escaped = (trailingBackslashes & 1) != 0;
            trailingBackslashes = 0;
            if (c == '<' && !escaped) {
                int close = findTagClose(input, i + 1);
                if (close > i + 1) {
                    String inner = input.substring(i + 1, close).trim();
                    if (looksLikeMiniTag(inner)) {
                        boolean isClose = inner.charAt(0) == '/';
                        int nextDepth = nextNestingDepth(depth, inner);
                        if (isClose) {
                            if (depth > 0 && totalTags < tagLimit) {
                                totalTags++;
                                depth = nextDepth;
                                out.append(input, i, close + 1);
                            }
                            i = close;
                            continue;
                        }
                        if (totalTags < tagLimit && nextDepth <= depthLimit) {
                            totalTags++;
                            depth = nextDepth;
                            out.append(input, i, close + 1);
                        }
                        i = close;
                        continue;
                    }
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    private static int nextNestingDepth(int currentDepth, String inner) {
        if (inner == null || inner.isEmpty()) {
            return currentDepth;
        }
        char first = inner.charAt(0);
        if (first == '/') {
            return Math.max(0, currentDepth - 1);
        }
        String lower = inner.toLowerCase(Locale.ROOT);
        if ("reset".equals(lower)) {
            return 0;
        }
        if ("newline".equals(lower) || "br".equals(lower) || first == '!') {
            return currentDepth;
        }
        if (inner.endsWith("/")) {
            return currentDepth;
        }
        return currentDepth + 1;
    }

    private static int findTagClose(String input, int start) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = start; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch == '\\' && (inSingle || inDouble) && i + 1 < input.length()) {
                i++;
                continue;
            }
            if (ch == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (ch == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (ch == '>' && !inSingle && !inDouble) {
                return i;
            } else if (ch == '<' && !inSingle && !inDouble) {
                return -1;
            }
        }
        return -1;
    }

    private static boolean isDisallowedMiniTag(String inner) {
        if (inner == null || inner.isEmpty()) {
            return false;
        }
        String s = inner;
        if (s.charAt(0) == '/' || s.charAt(0) == '!') {
            s = s.substring(1).trim();
        }
        int colon = s.indexOf(':');
        String tagName = (colon >= 0 ? s.substring(0, colon) : s).trim().toLowerCase(Locale.ROOT);
        return DISALLOWED_MINI_TAGS.contains(tagName);
    }

    /**
     * Converts legacy {@code &x} / {@code §x}, {@code &#RRGGBB} / {@code §#RRGGBB}, and Bungee hex
     * ({@code §x§R§R§G§G§B§B}) codes into MiniMessage tags while preserving native MiniMessage
     * tags and literal ampersands (e.g. {@code "A & B"}).
     */
    public static String toMiniMessage(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(input.length() + 16);
        int len = input.length();
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if ((c == '&' || c == '§') && i + 1 < len) {
                char next = input.charAt(i + 1);
                // Bungee hex: §x§R§R§G§G§B§B (14 chars total)
                if ((next == 'x' || next == 'X') && i + 13 < len) {
                    String hex = extractBungeeHex(input, i + 2);
                    if (hex != null) {
                        out.append("<#").append(hex).append('>');
                        i += 13;
                        continue;
                    }
                }
                // Short hex: &#RRGGBB or §#RRGGBB (8 chars total)
                if (next == '#' && i + 7 < len) {
                    String candidate = input.substring(i + 2, i + 8);
                    if (isHex6(candidate)) {
                        out.append("<#").append(candidate).append('>');
                        i += 7;
                        continue;
                    }
                }
                String tag = legacyCodeToMiniTag(Character.toLowerCase(next));
                if (tag != null) {
                    out.append(tag);
                    i++;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * Converts a MiniMessage and/or {@code &}-formatted string into legacy {@code §}-formatted text
     * for platforms without Adventure MiniMessage (BungeeCord, Bukkit 1.8–1.16).
     *
     * @param input       source text (MiniMessage tags, legacy {@code &}/{@code §}, or plain text)
     * @param supportsHex {@code true} on 1.16+/Bungee to emit {@code §x§R§R§G§G§B§B}; {@code false}
     *                    on 1.8–1.15 to approximate/strip hex cleanly
     */
    public static String toLegacySection(String input, boolean supportsHex) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(input.length());
        int len = input.length();
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            // Translate legacy & codes and &#RRGGBB
            if ((c == '&' || c == '§') && i + 1 < len) {
                char next = input.charAt(i + 1);
                if (next == '#' && i + 7 < len) {
                    String hex = input.substring(i + 2, i + 8);
                    if (isHex6(hex)) {
                        appendHexLegacy(out, hex, supportsHex);
                        i += 7;
                        continue;
                    }
                }
                if (isLegacyCode(Character.toLowerCase(next))) {
                    out.append('§').append(Character.toLowerCase(next));
                    i++;
                    continue;
                }
            }
            // Translate MiniMessage tags <...>
            if (c == '<') {
                int close = input.indexOf('>', i + 1);
                if (close > i + 1) {
                    String inner = input.substring(i + 1, close).trim();
                    if (looksLikeMiniTag(inner)) {
                        appendMiniTagAsLegacy(out, inner, supportsHex);
                        i = close;
                        continue;
                    }
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * Convert milliseconds to Minecraft ticks (20 ticks/sec = 50 ms/tick).
     */
    public static int msToTicks(int ms) {
        if (ms <= 0) {
            return 0;
        }
        return Math.max(0, Math.round(ms / 50.0f));
    }

    private static boolean looksLikeMiniTag(String inner) {
        if (inner.isEmpty()) {
            return false;
        }
        char first = inner.charAt(0);
        if (first == '/' || first == '#' || first == '!') {
            return inner.length() > 1;
        }
        return Character.isLetter(first);
    }

    private static void appendMiniTagAsLegacy(StringBuilder out, String inner, boolean supportsHex) {
        String lower = inner.toLowerCase(Locale.ROOT);
        if (lower.startsWith("/")) {
            // Closing tag: reset formatting on color/gradient/decoration close.
            String closed = lower.substring(1).trim();
            if ("bold".equals(closed) || "b".equals(closed)
                    || "italic".equals(closed) || "i".equals(closed) || "em".equals(closed)
                    || "underlined".equals(closed) || "u".equals(closed)
                    || "strikethrough".equals(closed) || "st".equals(closed)
                    || "obfuscated".equals(closed) || "obf".equals(closed)
                    || "gradient".equals(closed) || "rainbow".equals(closed)
                    || "color".equals(closed) || "c".equals(closed)
                    || TAG_TO_LEGACY.containsKey(closed)
                    || (closed.startsWith("#") && isHex6(closed.substring(1)))) {
                out.append("§r");
            }
            return;
        }
        if (lower.startsWith("#") && lower.length() == 7 && isHex6(lower.substring(1))) {
            appendHexLegacy(out, lower.substring(1), supportsHex);
            return;
        }
        String direct = TAG_TO_LEGACY.get(lower);
        if (direct != null) {
            out.append(direct);
            return;
        }
        if (lower.startsWith("color:") || lower.startsWith("c:") || lower.startsWith("colour:")) {
            int colon = lower.indexOf(':');
            String arg = lower.substring(colon + 1).trim();
            if (arg.startsWith("#") && arg.length() == 7 && isHex6(arg.substring(1))) {
                appendHexLegacy(out, arg.substring(1), supportsHex);
            } else {
                String mapped = TAG_TO_LEGACY.get(arg);
                if (mapped != null) {
                    out.append(mapped);
                }
            }
            return;
        }
        if (lower.startsWith("gradient:")) {
            // Pick first stop color as graceful legacy fallback.
            String[] parts = lower.substring("gradient:".length()).split(":");
            if (parts.length > 0) {
                String first = parts[0].trim();
                if (first.startsWith("#") && first.length() == 7 && isHex6(first.substring(1))) {
                    appendHexLegacy(out, first.substring(1), supportsHex);
                } else {
                    String mapped = TAG_TO_LEGACY.get(first);
                    if (mapped != null) {
                        out.append(mapped);
                    }
                }
            }
        }
        // Other MiniMessage tags (click, hover, font, insertion, etc.) are stripped cleanly.
    }

    private static void appendHexLegacy(StringBuilder out, String hex6, boolean supportsHex) {
        if (supportsHex) {
            out.append("§x");
            for (int i = 0; i < 6; i++) {
                out.append('§').append(Character.toLowerCase(hex6.charAt(i)));
            }
            return;
        }
        out.append(nearestLegacyColor(hex6));
    }

    private static String nearestLegacyColor(String hex6) {
        int rgb = Integer.parseInt(hex6, 16);
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        int[][] palette = {
                {0x00, 0x00, 0x00}, // 0 black
                {0x00, 0x00, 0xAA}, // 1 dark_blue
                {0x00, 0xAA, 0x00}, // 2 dark_green
                {0x00, 0xAA, 0xAA}, // 3 dark_aqua
                {0xAA, 0x00, 0x00}, // 4 dark_red
                {0xAA, 0x00, 0xAA}, // 5 dark_purple
                {0xFF, 0xAA, 0x00}, // 6 gold
                {0xAA, 0xAA, 0xAA}, // 7 gray
                {0x55, 0x55, 0x55}, // 8 dark_gray
                {0x55, 0x55, 0xFF}, // 9 blue
                {0x55, 0xFF, 0x55}, // a green
                {0x55, 0xFF, 0xFF}, // b aqua
                {0xFF, 0x55, 0x55}, // c red
                {0xFF, 0x55, 0xFF}, // d light_purple
                {0xFF, 0xFF, 0x55}, // e yellow
                {0xFF, 0xFF, 0xFF}  // f white
        };
        char[] codes = "0123456789abcdef".toCharArray();
        int bestIdx = 15;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < palette.length; i++) {
            int dr = r - palette[i][0];
            int dg = g - palette[i][1];
            int db = b - palette[i][2];
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) {
                bestDist = dist;
                bestIdx = i;
            }
        }
        return "§" + codes[bestIdx];
    }

    private static String extractBungeeHex(String input, int start) {
        StringBuilder hex = new StringBuilder(6);
        for (int j = 0; j < 6; j++) {
            char prefix = input.charAt(start + j * 2);
            char digit = input.charAt(start + j * 2 + 1);
            if ((prefix != '&' && prefix != '§') || !isHexChar(digit)) {
                return null;
            }
            hex.append(digit);
        }
        return hex.toString();
    }

    private static boolean isHex6(String s) {
        if (s == null || s.length() != 6) {
            return false;
        }
        for (int i = 0; i < 6; i++) {
            if (!isHexChar(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isHexChar(char c) {
        return (c >= '0' && c <= '9')
                || (c >= 'a' && c <= 'f')
                || (c >= 'A' && c <= 'F');
    }

    private static boolean isLegacyCode(char c) {
        return (c >= '0' && c <= '9')
                || (c >= 'a' && c <= 'f')
                || (c >= 'k' && c <= 'o')
                || c == 'r';
    }

    private static String legacyCodeToMiniTag(char c) {
        switch (c) {
            case '0': return "<black>";
            case '1': return "<dark_blue>";
            case '2': return "<dark_green>";
            case '3': return "<dark_aqua>";
            case '4': return "<dark_red>";
            case '5': return "<dark_purple>";
            case '6': return "<gold>";
            case '7': return "<gray>";
            case '8': return "<dark_gray>";
            case '9': return "<blue>";
            case 'a': return "<green>";
            case 'b': return "<aqua>";
            case 'c': return "<red>";
            case 'd': return "<light_purple>";
            case 'e': return "<yellow>";
            case 'f': return "<white>";
            case 'k': return "<obfuscated>";
            case 'l': return "<bold>";
            case 'm': return "<strikethrough>";
            case 'n': return "<underlined>";
            case 'o': return "<italic>";
            case 'r': return "<reset>";
            default: return null;
        }
    }
}
