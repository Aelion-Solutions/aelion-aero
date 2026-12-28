package com.aelion.aero.module;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** A command of a module. Build it with {@link #named(String)}. */
public final class ModuleCommand {

    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,32}");

    /** Runs the command. */
    public interface Handler {
        /**
         * @param sender who ran the command
         * @param args   words after the command name
         * @throws Exception logged by Aero; the sender sees a short error message
         */
        void run(ModuleSender sender, String[] args) throws Exception;
    }

    /** Suggests values for the last word. */
    public interface Completer {
        /**
         * @param sender who is typing
         * @param args   words so far; the last one is incomplete and may be empty
         * @return suggestions; Aero drops those that do not start with the last word
         * @throws Exception logged by Aero
         */
        List<String> complete(ModuleSender sender, String[] args) throws Exception;
    }

    private final String name;
    private final List<String> aliases;
    private final String permission;
    private final Handler handler;
    private final Completer completer;

    private ModuleCommand(Builder builder) {
        this.name = builder.name;
        this.aliases = Collections.unmodifiableList(new ArrayList<String>(builder.aliases));
        this.permission = builder.permission;
        this.handler = builder.handler;
        this.completer = builder.completer;
    }

    /**
     * @param name command name without slash
     * @return new builder
     */
    public static Builder named(String name) {
        return new Builder(checkName(name));
    }

    /** @return command name */
    public String name() {
        return name;
    }

    /** @return other names */
    public List<String> aliases() {
        return aliases;
    }

    /** @return permission needed to see and run the command, or {@code null} for everyone */
    public String permission() {
        return permission;
    }

    /** @return handler */
    public Handler handler() {
        return handler;
    }

    /** @return completer, or {@code null} */
    public Completer completer() {
        return completer;
    }

    private static String checkName(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (!NAME.matcher(lower).matches()) {
            throw new IllegalArgumentException("Invalid command name: " + name);
        }
        return lower;
    }

    /** Collects the parts of a command. */
    public static final class Builder {
        private final String name;
        private final List<String> aliases = new ArrayList<String>();
        private String permission;
        private Handler handler;
        private Completer completer;

        private Builder(String name) {
            this.name = name;
        }

        /**
         * @param names other names
         * @return this
         */
        public Builder aliases(String... names) {
            for (String alias : Arrays.asList(names)) {
                aliases.add(checkName(alias));
            }
            return this;
        }

        /**
         * @param node permission needed to see and run the command
         * @return this
         */
        public Builder permission(String node) {
            this.permission = node;
            return this;
        }

        /**
         * @param completer suggests values
         * @return this
         */
        public Builder completer(Completer completer) {
            this.completer = completer;
            return this;
        }

        /**
         * @param handler runs the command
         * @return the finished command
         */
        public ModuleCommand handler(Handler handler) {
            if (handler == null) {
                throw new IllegalArgumentException("A command needs a handler");
            }
            this.handler = handler;
            return new ModuleCommand(this);
        }
    }
}
