package com.aelion.aero.common.readiness;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable snapshot of the readiness gate state at a point in time.
 */
public final class ReadinessSnapshot {

    private static final ReadinessSnapshot DISABLED_SNAPSHOT = new ReadinessSnapshot(
            ReadinessState.DISABLED,
            "",
            Collections.<String>emptySet(),
            Collections.<String>emptySet());

    private final ReadinessState state;
    private final String reason;
    private final Set<String> missingPlugins;
    private final Set<String> pendingSignals;

    public ReadinessSnapshot(
            ReadinessState state,
            String reason,
            Set<String> missingPlugins,
            Set<String> pendingSignals
    ) {
        this.state = state == null ? ReadinessState.DISABLED : state;
        this.reason = reason == null ? "" : reason;
        this.missingPlugins = missingPlugins == null || missingPlugins.isEmpty()
                ? Collections.<String>emptySet()
                : Collections.unmodifiableSet(new LinkedHashSet<String>(missingPlugins));
        this.pendingSignals = pendingSignals == null || pendingSignals.isEmpty()
                ? Collections.<String>emptySet()
                : Collections.unmodifiableSet(new LinkedHashSet<String>(pendingSignals));
    }

    public static ReadinessSnapshot disabled() {
        return DISABLED_SNAPSHOT;
    }

    public ReadinessState state() {
        return state;
    }

    public String reason() {
        return reason;
    }

    public Set<String> missingPlugins() {
        return missingPlugins;
    }

    public Set<String> pendingSignals() {
        return pendingSignals;
    }

    public boolean isJoinable() {
        return state.isReadyForTraffic();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ReadinessSnapshot)) {
            return false;
        }
        ReadinessSnapshot that = (ReadinessSnapshot) o;
        return state == that.state
                && reason.equals(that.reason)
                && missingPlugins.equals(that.missingPlugins)
                && pendingSignals.equals(that.pendingSignals);
    }

    @Override
    public int hashCode() {
        return Objects.hash(state, reason, missingPlugins, pendingSignals);
    }

    @Override
    public String toString() {
        return "ReadinessSnapshot{state=" + state
                + ", reason='" + reason + '\''
                + ", missingPlugins=" + missingPlugins
                + ", pendingSignals=" + pendingSignals + '}';
    }
}
