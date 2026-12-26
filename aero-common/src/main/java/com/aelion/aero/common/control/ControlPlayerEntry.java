package com.aelion.aero.common.control;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Online player entry for {@code GET /v1/players}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class ControlPlayerEntry {

    private String uuid;
    private String name;
    private long pingMs = -1L;
    private int protocolVersion = -1;
    private long connectedAtEpochMs;

    public ControlPlayerEntry() {
    }

    public ControlPlayerEntry(String uuid, String name) {
        this(uuid, name, -1L, -1, 0L);
    }

    public ControlPlayerEntry(
            String uuid,
            String name,
            long pingMs,
            int protocolVersion,
            long connectedAtEpochMs
    ) {
        this.uuid = uuid;
        this.name = name;
        this.pingMs = pingMs;
        this.protocolVersion = protocolVersion;
        this.connectedAtEpochMs = connectedAtEpochMs;
    }

    public String getUuid() {
        return uuid;
    }

    public void setUuid(String uuid) {
        this.uuid = uuid;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public long getPingMs() {
        return pingMs;
    }

    public void setPingMs(long pingMs) {
        this.pingMs = pingMs;
    }

    public int getProtocolVersion() {
        return protocolVersion;
    }

    public void setProtocolVersion(int protocolVersion) {
        this.protocolVersion = protocolVersion;
    }

    public long getConnectedAtEpochMs() {
        return connectedAtEpochMs;
    }

    public void setConnectedAtEpochMs(long connectedAtEpochMs) {
        this.connectedAtEpochMs = connectedAtEpochMs;
    }
}
