package com.aelion.aero.module;

/** Someone who can run commands and read messages: a player or the console. */
public interface ModuleSender {

    /** @return player name, or the platform's name for the console */
    String name();

    /**
     * @param permission permission node
     * @return whether the sender has it
     */
    boolean hasPermission(String permission);

    /** @param text message to send */
    void send(ModuleText text);

    /** @param legacyText message with {@code §} colours */
    default void send(String legacyText) {
        send(ModuleText.of(legacyText));
    }

    /**
     * Read a limit from permissions such as {@code aelion.party.size.12}.
     *
     * @param prefix   node without the number, for example {@code aelion.party.size}
     * @param fallback value when the sender has no such node
     * @param max      highest number to look for
     * @return the highest number the sender has, or {@code fallback}
     */
    default int permissionLimit(String prefix, int fallback, int max) {
        for (int i = max; i >= 0; i--) {
            if (hasPermission(prefix + "." + i)) {
                return i;
            }
        }
        return fallback;
    }
}
