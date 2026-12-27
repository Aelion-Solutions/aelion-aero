package com.aelion.aero.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Body for {@code POST /api/aero/v1/self/status}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class SelfStatusRequest {

    private String motd;
    private Integer currentPlayers;
    private Integer maxPlayers;
    private double[] tps;
    private Double mspt;
    private Boolean draining;
    private Boolean joinable;
    private Boolean localJoinable;
    private String customState;
    private String gameGroup;
    private String mapName;
    private Long heapUsedMb;
    private Long heapMaxMb;
    private String readinessState;
    private String readinessReason;

    public SelfStatusRequest() {
    }

    public SelfStatusRequest(String motd, Integer currentPlayers, Integer maxPlayers) {
        this.motd = motd;
        this.currentPlayers = currentPlayers;
        this.maxPlayers = maxPlayers;
    }

    public String getMotd() {
        return motd;
    }

    public void setMotd(String motd) {
        this.motd = motd;
    }

    public Integer getCurrentPlayers() {
        return currentPlayers;
    }

    public void setCurrentPlayers(Integer currentPlayers) {
        this.currentPlayers = currentPlayers;
    }

    public Integer getMaxPlayers() {
        return maxPlayers;
    }

    public void setMaxPlayers(Integer maxPlayers) {
        this.maxPlayers = maxPlayers;
    }

    public double[] getTps() {
        return tps;
    }

    public void setTps(double[] tps) {
        this.tps = tps;
    }

    public Double getMspt() {
        return mspt;
    }

    public void setMspt(Double mspt) {
        this.mspt = mspt;
    }

    public Boolean getDraining() {
        return draining;
    }

    public void setDraining(Boolean draining) {
        this.draining = draining;
    }

    public Boolean getJoinable() {
        return joinable;
    }

    public void setJoinable(Boolean joinable) {
        this.joinable = joinable;
    }

    public Boolean getLocalJoinable() {
        return localJoinable;
    }

    public void setLocalJoinable(Boolean localJoinable) {
        this.localJoinable = localJoinable;
    }

    public String getCustomState() {
        return customState;
    }

    public void setCustomState(String customState) {
        this.customState = customState;
    }

    public String getGameGroup() {
        return gameGroup;
    }

    public void setGameGroup(String gameGroup) {
        this.gameGroup = gameGroup;
    }

    public String getMapName() {
        return mapName;
    }

    public void setMapName(String mapName) {
        this.mapName = mapName;
    }

    public Long getHeapUsedMb() {
        return heapUsedMb;
    }

    public void setHeapUsedMb(Long heapUsedMb) {
        this.heapUsedMb = heapUsedMb;
    }

    public Long getHeapMaxMb() {
        return heapMaxMb;
    }

    public void setHeapMaxMb(Long heapMaxMb) {
        this.heapMaxMb = heapMaxMb;
    }

    public String getReadinessState() {
        return readinessState;
    }

    public void setReadinessState(String readinessState) {
        this.readinessState = readinessState;
    }

    public String getReadinessReason() {
        return readinessReason;
    }

    public void setReadinessReason(String readinessReason) {
        this.readinessReason = readinessReason;
    }
}
