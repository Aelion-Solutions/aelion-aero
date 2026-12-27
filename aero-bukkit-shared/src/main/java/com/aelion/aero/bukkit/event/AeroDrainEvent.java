package com.aelion.aero.bukkit.event;

import com.aelion.aero.common.security.ApiWhitelistGuard;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * Fired on the Bukkit/Paper primary thread when this server enters or exits graceful drain.
 */
public final class AeroDrainEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final boolean draining;
    private final String reason;
    private final int countdownSeconds;
    private final String targetGroup;

    public AeroDrainEvent(boolean draining, String reason, int countdownSeconds, String targetGroup) {
        super(false);
        ApiWhitelistGuard.requireInternalAeroCaller("AeroDrainEvent.<init>");
        this.draining = draining;
        this.reason = reason == null ? "" : reason;
        this.countdownSeconds = Math.max(0, countdownSeconds);
        this.targetGroup = targetGroup;
    }

    /**
     * {@code true} when the server entered graceful drain; {@code false} when drain was cancelled.
     */
    public boolean isDraining() {
        return draining;
    }

    /**
     * Human-readable drain reason or message (never {@code null}; empty if omitted).
     */
    public String getReason() {
        return reason;
    }

    /**
     * Countdown seconds configured for the drain, or {@code 0} on immediate evacuation / cancel.
     */
    public int getCountdownSeconds() {
        return countdownSeconds;
    }

    /**
     * Optional evacuation target group name/id, or {@code null} if using automatic fallback.
     */
    public String getTargetGroup() {
        return targetGroup;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
