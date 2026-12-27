package com.aelion.aero.common.readiness;

/**
 * Lifecycle state of the startup readiness gate.
 */
public enum ReadinessState {
    /** Readiness gate is disabled in configuration; zero change to server startup or traffic. */
    DISABLED,
    /** Readiness gate is enabled and waiting for required plugins and/or signals. */
    PENDING,
    /** All required plugins are enabled and all required signals have been received. */
    READY,
    /** A required plugin failed/disabled, an explicit failure was reported, or timeout expired. */
    FAILED;

    /**
     * Returns {@code true} when this state blocks player joins and marks the server unready.
     */
    public boolean isBlocking() {
        return this == PENDING || this == FAILED;
    }

    /**
     * Returns {@code true} when this state allows normal joinability and health checks.
     */
    public boolean isReadyForTraffic() {
        return this == DISABLED || this == READY;
    }
}
