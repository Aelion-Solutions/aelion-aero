package com.aelion.aero.module;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Chat text with colours, clicks and hover text for every server version.
 *
 * <pre>{@code
 * ModuleText.of("§7Alex invited you. ")
 *         .append(ModuleText.of("§a[Join]").runCommand("/party accept Alex").hover("§7Click to join"));
 * }</pre>
 *
 * <p>Immutable. Colours use {@code §} codes and do not carry over to appended text. Clicks and hover
 * text are plain values, so player names in them cannot add formatting of their own.
 */
public final class ModuleText {

    /** What a click does. */
    public enum Click {
        /** Run a command as the player. */
        RUN_COMMAND,
        /** Put text into the player's chat box. */
        SUGGEST_COMMAND,
        /** Open a web page. */
        OPEN_URL
    }

    /** One piece of text with its own click and hover text. */
    public static final class Part {
        private final String text;
        private final Click click;
        private final String clickValue;
        private final String hover;

        private Part(String text, Click click, String clickValue, String hover) {
            this.text = text;
            this.click = click;
            this.clickValue = clickValue;
            this.hover = hover;
        }

        /** @return text with {@code §} codes */
        public String text() {
            return text;
        }

        /** @return click action, or {@code null} */
        public Click click() {
            return click;
        }

        /** @return command, text or address of the click, or {@code null} */
        public String clickValue() {
            return clickValue;
        }

        /** @return hover text with {@code §} codes, or {@code null} */
        public String hover() {
            return hover;
        }
    }

    private final List<Part> parts;

    private ModuleText(List<Part> parts) {
        this.parts = Collections.unmodifiableList(parts);
    }

    /**
     * @param legacyText text with {@code §} codes
     * @return the text
     */
    public static ModuleText of(String legacyText) {
        return new ModuleText(Collections.singletonList(
                new Part(legacyText == null ? "" : legacyText, null, null, null)));
    }

    /**
     * @param other text to add at the end
     * @return new text
     */
    public ModuleText append(ModuleText other) {
        List<Part> joined = new ArrayList<Part>(parts);
        joined.addAll(other.parts);
        return new ModuleText(joined);
    }

    /**
     * @param legacyText text with {@code §} codes to add at the end
     * @return new text
     */
    public ModuleText append(String legacyText) {
        return append(of(legacyText));
    }

    /**
     * Run a command when any part of this text is clicked.
     *
     * @param command command with its slash
     * @return new text
     */
    public ModuleText runCommand(String command) {
        return click(Click.RUN_COMMAND, command);
    }

    /**
     * Put text into the chat box when any part of this text is clicked.
     *
     * @param text text to put there
     * @return new text
     */
    public ModuleText suggestCommand(String text) {
        return click(Click.SUGGEST_COMMAND, text);
    }

    /**
     * Open a web page when any part of this text is clicked.
     *
     * @param url address starting with {@code http://} or {@code https://}
     * @return new text
     */
    public ModuleText openUrl(String url) {
        return click(Click.OPEN_URL, url);
    }

    /**
     * @param legacyText text with {@code §} codes to show when hovering over any part of this text
     * @return new text
     */
    public ModuleText hover(String legacyText) {
        List<Part> changed = new ArrayList<Part>();
        for (Part part : parts) {
            changed.add(new Part(part.text, part.click, part.clickValue, legacyText));
        }
        return new ModuleText(changed);
    }

    /** @return the pieces of this text in order */
    public List<Part> parts() {
        return parts;
    }

    /** @return all text without clicks and hover text */
    public String legacyText() {
        StringBuilder sb = new StringBuilder();
        for (Part part : parts) {
            if (sb.length() > 0) {
                sb.append("§r");
            }
            sb.append(part.text);
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return legacyText();
    }

    private ModuleText click(Click click, String value) {
        List<Part> changed = new ArrayList<Part>();
        for (Part part : parts) {
            changed.add(new Part(part.text, click, value, part.hover));
        }
        return new ModuleText(changed);
    }
}
