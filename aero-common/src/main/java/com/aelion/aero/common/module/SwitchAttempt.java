package com.aelion.aero.common.module;

import com.aelion.aero.module.ServerSwitch;
import java.util.UUID;

/** One switch to another server, on its way through a module's handler. */
public final class SwitchAttempt implements ServerSwitch {

    private final UUID player;
    private final String from;
    private final String to;
    private final boolean startedByAero;
    private boolean cancelled;

    public SwitchAttempt(UUID player, String from, String to, boolean startedByAero) {
        this.player = player;
        this.from = from;
        this.to = to;
        this.startedByAero = startedByAero;
    }

    @Override
    public UUID player() {
        return player;
    }

    @Override
    public String from() {
        return from;
    }

    @Override
    public String to() {
        return to;
    }

    @Override
    public boolean startedByAero() {
        return startedByAero;
    }

    @Override
    public void cancel() {
        cancelled = true;
    }

    @Override
    public boolean cancelled() {
        return cancelled;
    }
}
