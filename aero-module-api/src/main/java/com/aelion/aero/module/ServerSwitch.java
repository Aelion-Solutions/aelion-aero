package com.aelion.aero.module;

import java.util.UUID;

/** A player is about to move to another server. */
public interface ServerSwitch {

    /** @return player id */
    UUID player();

    /** @return name of the server the player is on */
    String from();

    /** @return name of the server the player wants to go to */
    String to();

    /**
     * @return {@code true} if Aero is moving the player there, for example from the queue or through
     *         {@code transferTogether}
     */
    boolean startedByAero();

    /** Keep the player on the current server. */
    void cancel();

    /** @return whether a handler cancelled the switch */
    boolean cancelled();
}
