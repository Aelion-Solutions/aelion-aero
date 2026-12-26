package com.aelion.aero.common.control;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Response body for {@code POST /v1/broadcast}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class ControlBroadcastResponse {

    private boolean ok;
    private int delivered;
    private String type;
    private boolean targeted;

    public ControlBroadcastResponse() {
    }

    public ControlBroadcastResponse(boolean ok, int delivered, String type, boolean targeted) {
        this.ok = ok;
        this.delivered = delivered;
        this.type = type;
        this.targeted = targeted;
    }

    public static ControlBroadcastResponse ok(int delivered, ControlBroadcastRequest.Type type, boolean targeted) {
        return new ControlBroadcastResponse(
                true,
                Math.max(0, delivered),
                type == null ? ControlBroadcastRequest.Type.CHAT.wire() : type.wire(),
                targeted);
    }

    public boolean isOk() {
        return ok;
    }

    public void setOk(boolean ok) {
        this.ok = ok;
    }

    public int getDelivered() {
        return delivered;
    }

    public void setDelivered(int delivered) {
        this.delivered = delivered;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public boolean isTargeted() {
        return targeted;
    }

    public void setTargeted(boolean targeted) {
        this.targeted = targeted;
    }
}
