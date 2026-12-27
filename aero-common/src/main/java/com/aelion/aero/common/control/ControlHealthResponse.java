package com.aelion.aero.common.control;

import com.aelion.aero.common.AeroConstants;
import com.aelion.aero.common.AeroVersion;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ControlHealthResponse {

    private boolean ok = true;
    private Boolean ready;
    private Boolean draining;
    private String customState;
    private Boolean localJoinable;
    private String gameGroup;
    private String mapName;
    private String readinessState;
    private String readinessReason;
    private String plugin = AeroConstants.NAME;
    private String version = AeroVersion.VERSION;
    private double[] tps;
    private Double tps1m;
    private Double tps5m;
    private Double tps15m;
    private Double mspt;
    private Long heapUsedMb;
    private Long heapMaxMb;
    private Integer onlinePlayers;
    private Integer maxPlayers;

    public ControlHealthResponse() {
    }

    public static ControlHealthResponse ok() {
        ControlHealthResponse r = new ControlHealthResponse();
        r.ok = true;
        r.ready = Boolean.TRUE;
        return r;
    }

    public static ControlHealthResponse starting() {
        ControlHealthResponse r = new ControlHealthResponse();
        r.ok = false;
        r.ready = Boolean.FALSE;
        return r;
    }

    public ControlHealthResponse withDraining(boolean draining) {
        this.draining = Boolean.valueOf(draining);
        return this;
    }

    public ControlHealthResponse withCustomState(String customState) {
        this.customState = customState;
        return this;
    }

    public ControlHealthResponse withLocalJoinable(Boolean localJoinable) {
        this.localJoinable = localJoinable;
        return this;
    }

    public ControlHealthResponse withGameGroup(String gameGroup) {
        this.gameGroup = gameGroup;
        return this;
    }

    public ControlHealthResponse withMapName(String mapName) {
        this.mapName = mapName;
        return this;
    }

    public ControlHealthResponse withReadiness(String readinessState, String readinessReason) {
        this.readinessState = readinessState;
        this.readinessReason = (readinessReason == null || readinessReason.isEmpty()) ? null : readinessReason;
        return this;
    }

    public ControlHealthResponse withPlayers(int online, int max) {
        this.onlinePlayers = Integer.valueOf(Math.max(0, online));
        this.maxPlayers = Integer.valueOf(Math.max(0, max));
        return this;
    }

    public ControlHealthResponse withHeap(long usedMb, long maxMb) {
        this.heapUsedMb = Long.valueOf(Math.max(0L, usedMb));
        this.heapMaxMb = Long.valueOf(Math.max(0L, maxMb));
        return this;
    }

    public ControlHealthResponse withTps(double tps1m, double tps5m, double tps15m, Double mspt) {
        this.tps = new double[] {tps1m, tps5m, tps15m};
        this.tps1m = Double.valueOf(tps1m);
        this.tps5m = Double.valueOf(tps5m);
        this.tps15m = Double.valueOf(tps15m);
        this.mspt = mspt;
        return this;
    }

    public boolean isOk() {
        return ok;
    }

    public void setOk(boolean ok) {
        this.ok = ok;
    }

    public Boolean getReady() {
        return ready;
    }

    public void setReady(Boolean ready) {
        this.ready = ready;
    }

    public Boolean getDraining() {
        return draining;
    }

    public void setDraining(Boolean draining) {
        this.draining = draining;
    }

    public String getCustomState() {
        return customState;
    }

    public void setCustomState(String customState) {
        this.customState = customState;
    }

    public Boolean getLocalJoinable() {
        return localJoinable;
    }

    public void setLocalJoinable(Boolean localJoinable) {
        this.localJoinable = localJoinable;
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

    public String getPlugin() {
        return plugin;
    }

    public void setPlugin(String plugin) {
        this.plugin = plugin;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public double[] getTps() {
        return tps;
    }

    public void setTps(double[] tps) {
        this.tps = tps;
    }

    public Double getTps1m() {
        return tps1m;
    }

    public void setTps1m(Double tps1m) {
        this.tps1m = tps1m;
    }

    public Double getTps5m() {
        return tps5m;
    }

    public void setTps5m(Double tps5m) {
        this.tps5m = tps5m;
    }

    public Double getTps15m() {
        return tps15m;
    }

    public void setTps15m(Double tps15m) {
        this.tps15m = tps15m;
    }

    public Double getMspt() {
        return mspt;
    }

    public void setMspt(Double mspt) {
        this.mspt = mspt;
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

    public Integer getOnlinePlayers() {
        return onlinePlayers;
    }

    public void setOnlinePlayers(Integer onlinePlayers) {
        this.onlinePlayers = onlinePlayers;
    }

    public Integer getMaxPlayers() {
        return maxPlayers;
    }

    public void setMaxPlayers(Integer maxPlayers) {
        this.maxPlayers = maxPlayers;
    }
}
