package com.aelion.aero.common.command;

/**
 * Immutable operator diagnostics snapshot rendered by {@code /ae status} and {@code /aes status}.
 */
public final class AeroStatusSnapshot {

    private final boolean controlEnabled;
    private final boolean controlListening;
    private final String controlBindAddress;
    private final String panelHost;
    private final boolean panelConfigured;
    private final long panelLastRttMillis;
    private final long fleetCacheAgeMillis;
    private final long fleetTotalConditionalRequests;
    private final long fleetEtagHits;
    private final int registeredBackends;
    private final int registeredGroups;
    private final Double tps1m;
    private final Double mspt;
    private final Long heapUsedMb;
    private final Long heapMaxMb;
    private final boolean draining;
    private final int drainRemainingSeconds;
    private final int drainingBackendsCount;
    private final String localState;
    private final Boolean localJoinable;
    private final int onlinePlayers;
    private final int maxPlayers;

    private AeroStatusSnapshot(Builder b) {
        this.controlEnabled = b.controlEnabled;
        this.controlListening = b.controlListening;
        this.controlBindAddress = b.controlBindAddress == null ? "" : b.controlBindAddress;
        this.panelHost = b.panelHost == null ? "" : b.panelHost;
        this.panelConfigured = b.panelConfigured;
        this.panelLastRttMillis = b.panelLastRttMillis;
        this.fleetCacheAgeMillis = b.fleetCacheAgeMillis;
        this.fleetTotalConditionalRequests = Math.max(0L, b.fleetTotalConditionalRequests);
        this.fleetEtagHits = Math.max(0L, b.fleetEtagHits);
        this.registeredBackends = Math.max(0, b.registeredBackends);
        this.registeredGroups = Math.max(0, b.registeredGroups);
        this.tps1m = b.tps1m;
        this.mspt = b.mspt;
        this.heapUsedMb = b.heapUsedMb;
        this.heapMaxMb = b.heapMaxMb;
        this.draining = b.draining;
        this.drainRemainingSeconds = Math.max(0, b.drainRemainingSeconds);
        this.drainingBackendsCount = Math.max(0, b.drainingBackendsCount);
        this.localState = b.localState;
        this.localJoinable = b.localJoinable;
        this.onlinePlayers = Math.max(0, b.onlinePlayers);
        this.maxPlayers = Math.max(0, b.maxPlayers);
    }

    public static Builder builder() {
        return new Builder();
    }

    public boolean controlEnabled() {
        return controlEnabled;
    }

    public boolean controlListening() {
        return controlListening;
    }

    public String controlBindAddress() {
        return controlBindAddress;
    }

    public String panelHost() {
        return panelHost;
    }

    public boolean panelConfigured() {
        return panelConfigured;
    }

    public long panelLastRttMillis() {
        return panelLastRttMillis;
    }

    public long fleetCacheAgeMillis() {
        return fleetCacheAgeMillis;
    }

    public long fleetTotalConditionalRequests() {
        return fleetTotalConditionalRequests;
    }

    public long fleetEtagHits() {
        return fleetEtagHits;
    }

    /**
     * ETag 304 hit ratio in {@code [0.0, 1.0]}, or {@code -1.0} if no conditional polls have run.
     */
    public double etagHitRatio() {
        if (fleetTotalConditionalRequests <= 0L) {
            return -1.0;
        }
        return (double) fleetEtagHits / (double) fleetTotalConditionalRequests;
    }

    public int registeredBackends() {
        return registeredBackends;
    }

    public int registeredGroups() {
        return registeredGroups;
    }

    public Double tps1m() {
        return tps1m;
    }

    public Double mspt() {
        return mspt;
    }

    public Long heapUsedMb() {
        return heapUsedMb;
    }

    public Long heapMaxMb() {
        return heapMaxMb;
    }

    public boolean draining() {
        return draining;
    }

    public int drainRemainingSeconds() {
        return drainRemainingSeconds;
    }

    public int drainingBackendsCount() {
        return drainingBackendsCount;
    }

    public String localState() {
        return localState;
    }

    public Boolean localJoinable() {
        return localJoinable;
    }

    public int onlinePlayers() {
        return onlinePlayers;
    }

    public int maxPlayers() {
        return maxPlayers;
    }

    public static final class Builder {
        private boolean controlEnabled;
        private boolean controlListening;
        private String controlBindAddress = "";
        private String panelHost = "";
        private boolean panelConfigured;
        private long panelLastRttMillis = -1L;
        private long fleetCacheAgeMillis = -1L;
        private long fleetTotalConditionalRequests;
        private long fleetEtagHits;
        private int registeredBackends;
        private int registeredGroups;
        private Double tps1m;
        private Double mspt;
        private Long heapUsedMb;
        private Long heapMaxMb;
        private boolean draining;
        private int drainRemainingSeconds;
        private int drainingBackendsCount;
        private String localState;
        private Boolean localJoinable;
        private int onlinePlayers;
        private int maxPlayers;

        public Builder control(boolean enabled, boolean listening, String bindAddress) {
            this.controlEnabled = enabled;
            this.controlListening = listening;
            this.controlBindAddress = bindAddress;
            return this;
        }

        public Builder panel(String host, boolean configured, long lastRttMillis) {
            this.panelHost = host;
            this.panelConfigured = configured;
            this.panelLastRttMillis = lastRttMillis;
            return this;
        }

        public Builder fleet(
                long cacheAgeMillis,
                long totalConditionalRequests,
                long etagHits,
                int registeredBackends,
                int registeredGroups
        ) {
            this.fleetCacheAgeMillis = cacheAgeMillis;
            this.fleetTotalConditionalRequests = totalConditionalRequests;
            this.fleetEtagHits = etagHits;
            this.registeredBackends = registeredBackends;
            this.registeredGroups = registeredGroups;
            return this;
        }

        public Builder performance(Double tps1m, Double mspt, Long heapUsedMb, Long heapMaxMb) {
            this.tps1m = tps1m;
            this.mspt = mspt;
            this.heapUsedMb = heapUsedMb;
            this.heapMaxMb = heapMaxMb;
            return this;
        }

        public Builder state(
                boolean draining,
                int drainRemainingSeconds,
                int drainingBackendsCount,
                String localState,
                Boolean localJoinable
        ) {
            this.draining = draining;
            this.drainRemainingSeconds = drainRemainingSeconds;
            this.drainingBackendsCount = drainingBackendsCount;
            this.localState = localState;
            this.localJoinable = localJoinable;
            return this;
        }

        public Builder players(int onlinePlayers, int maxPlayers) {
            this.onlinePlayers = onlinePlayers;
            this.maxPlayers = maxPlayers;
            return this;
        }

        public AeroStatusSnapshot build() {
            return new AeroStatusSnapshot(this);
        }
    }
}
