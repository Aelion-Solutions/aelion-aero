package com.aelion.aero.common.control;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Success body for player control actions.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ControlPlayerActionResponse {

    private boolean ok;
    private Boolean queued;
    private Integer queuePosition;
    private String group;

    public ControlPlayerActionResponse() {
    }

    public ControlPlayerActionResponse(boolean ok) {
        this.ok = ok;
    }

    public static ControlPlayerActionResponse ok() {
        return new ControlPlayerActionResponse(true);
    }

    public static ControlPlayerActionResponse queued(String group, int position) {
        ControlPlayerActionResponse resp = new ControlPlayerActionResponse(true);
        resp.queued = Boolean.TRUE;
        resp.queuePosition = Integer.valueOf(position);
        resp.group = group;
        return resp;
    }

    public boolean isOk() {
        return ok;
    }

    public void setOk(boolean ok) {
        this.ok = ok;
    }

    public Boolean getQueued() {
        return queued;
    }

    public void setQueued(Boolean queued) {
        this.queued = queued;
    }

    public Integer getQueuePosition() {
        return queuePosition;
    }

    public void setQueuePosition(Integer queuePosition) {
        this.queuePosition = queuePosition;
    }

    public String getGroup() {
        return group;
    }

    public void setGroup(String group) {
        this.group = group;
    }
}
