package com.aelion.aero.common.control;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Response body for {@code GET/POST /v1/drain}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ControlDrainResponse {

    private boolean ok = true;
    private boolean draining;
    private int remainingPlayers;
    private int countdownSeconds;
    private String server;
    private String message;

    public ControlDrainResponse() {
    }

    public static ControlDrainResponse of(
            boolean draining,
            int remainingPlayers,
            int countdownSeconds,
            String server,
            String message
    ) {
        ControlDrainResponse r = new ControlDrainResponse();
        r.ok = true;
        r.draining = draining;
        r.remainingPlayers = Math.max(0, remainingPlayers);
        r.countdownSeconds = Math.max(0, countdownSeconds);
        r.server = server;
        r.message = message;
        return r;
    }

    public boolean isOk() {
        return ok;
    }

    public void setOk(boolean ok) {
        this.ok = ok;
    }

    public boolean isDraining() {
        return draining;
    }

    public void setDraining(boolean draining) {
        this.draining = draining;
    }

    public int getRemainingPlayers() {
        return remainingPlayers;
    }

    public void setRemainingPlayers(int remainingPlayers) {
        this.remainingPlayers = remainingPlayers;
    }

    public int getCountdownSeconds() {
        return countdownSeconds;
    }

    public void setCountdownSeconds(int countdownSeconds) {
        this.countdownSeconds = countdownSeconds;
    }

    public String getServer() {
        return server;
    }

    public void setServer(String server) {
        this.server = server;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
