package com.aelion.aero.common.control;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Request body for {@code POST /v1/drain}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class ControlDrainRequest {

    /** Maximum accepted drain countdown (24 hours). */
    public static final int MAX_COUNTDOWN_SECONDS = 86_400;

    private boolean cancel;
    private Integer countdownSeconds;
    private String targetGroup;
    private String targetServer;
    private String server;
    private String reason;
    private String message;
    private String kickMessage;
    private Boolean broadcastTitle;
    private Boolean shutdownAfterDrain;

    public ControlDrainRequest() {
    }

    public boolean isCancel() {
        return cancel;
    }

    public void setCancel(boolean cancel) {
        this.cancel = cancel;
    }

    public Integer getCountdownSeconds() {
        return countdownSeconds;
    }

    public void setCountdownSeconds(Integer countdownSeconds) {
        this.countdownSeconds = countdownSeconds;
    }

    public int countdownSecondsOrDefault(int defaultSeconds) {
        int val = countdownSeconds == null ? defaultSeconds : countdownSeconds.intValue();
        if (val < 0) {
            return 0;
        }
        return Math.min(val, MAX_COUNTDOWN_SECONDS);
    }

    public String getTargetGroup() {
        return targetGroup;
    }

    public void setTargetGroup(String targetGroup) {
        this.targetGroup = targetGroup;
    }

    public String getTargetServer() {
        return targetServer;
    }

    public void setTargetServer(String targetServer) {
        this.targetServer = targetServer;
    }

    public String getServer() {
        return server;
    }

    public void setServer(String server) {
        this.server = server;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getKickMessage() {
        return kickMessage;
    }

    public void setKickMessage(String kickMessage) {
        this.kickMessage = kickMessage;
    }

    public Boolean getBroadcastTitle() {
        return broadcastTitle;
    }

    public void setBroadcastTitle(Boolean broadcastTitle) {
        this.broadcastTitle = broadcastTitle;
    }

    public boolean shouldBroadcastTitle() {
        return broadcastTitle == null || broadcastTitle.booleanValue();
    }

    public Boolean getShutdownAfterDrain() {
        return shutdownAfterDrain;
    }

    public void setShutdownAfterDrain(Boolean shutdownAfterDrain) {
        this.shutdownAfterDrain = shutdownAfterDrain;
    }

    public boolean shouldShutdownAfterDrain() {
        return Boolean.TRUE.equals(shutdownAfterDrain);
    }
}
