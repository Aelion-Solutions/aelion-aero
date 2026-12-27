package com.aelion.aero.common.readiness;

import com.aelion.aero.common.config.ReadinessGateConfig;
import com.aelion.aero.common.util.Strings;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Thread-safe, fail-closed startup readiness state machine.
 *
 * <p>When enabled, starts in {@link ReadinessState#PENDING} from tick 0 until:
 * <ul>
 *   <li>Server boot completes ({@code postLoad == true}) with every plugin in
 *       {@link ReadinessGateConfig#requiredPlugins()} present and enabled, AND</li>
 *   <li>Every signal in {@link ReadinessGateConfig#requireSignals()} has been reported via
 *       {@link #markReady(String)}.</li>
 * </ul>
 *
 * <p>Transitions to {@link ReadinessState#FAILED} are irreversible. All {@link Listener} callbacks
 * are dispatched outside the internal monitor lock.
 */
public final class ReadinessGate {

    public static final int MAX_REASON_LENGTH = 256;

    public interface Listener {
        void onReady(ReadinessSnapshot snapshot);

        void onFailed(ReadinessSnapshot snapshot);
    }

    private final ReadinessGateConfig config;
    private final LongSupplier clockMs;
    private final Listener listener;
    private final long startedAtMs;

    private final Object lock = new Object();
    private final Map<String, String> requiredPluginsByLower;
    private final Map<String, String> requiredSignalsByLower;
    private final Set<String> missingPlugins;
    private final Set<String> pendingSignals;
    private boolean serverLoaded;
    private boolean stopping;
    private volatile ReadinessSnapshot currentSnapshot;

    public ReadinessGate(ReadinessGateConfig config, Listener listener) {
        this(config, System::currentTimeMillis, listener);
    }

    public ReadinessGate(ReadinessGateConfig config, LongSupplier clockMs, Listener listener) {
        this.config = config == null ? ReadinessGateConfig.defaults() : config;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.listener = listener;
        this.startedAtMs = this.clockMs.getAsLong();

        Map<String, String> pluginMap = new LinkedHashMap<String, String>();
        for (String name : this.config.requiredPlugins()) {
            pluginMap.put(name.toLowerCase(Locale.ROOT), name);
        }
        this.requiredPluginsByLower = Collections.unmodifiableMap(pluginMap);

        Map<String, String> signalMap = new LinkedHashMap<String, String>();
        for (String sig : this.config.requireSignals()) {
            signalMap.put(sig.toLowerCase(Locale.ROOT), sig);
        }
        this.requiredSignalsByLower = Collections.unmodifiableMap(signalMap);

        if (!this.config.enabled()) {
            this.missingPlugins = new LinkedHashSet<String>();
            this.pendingSignals = new LinkedHashSet<String>();
            this.currentSnapshot = ReadinessSnapshot.disabled();
        } else {
            this.missingPlugins = new LinkedHashSet<String>(this.config.requiredPlugins());
            this.pendingSignals = new LinkedHashSet<String>(this.config.requireSignals());
            this.currentSnapshot = new ReadinessSnapshot(
                    ReadinessState.PENDING,
                    buildPendingReason(false, this.missingPlugins, this.pendingSignals),
                    this.missingPlugins,
                    this.pendingSignals);
        }
    }

    public ReadinessGateConfig config() {
        return config;
    }

    public boolean isEnabled() {
        return config.enabled();
    }

    public ReadinessState state() {
        return currentSnapshot.state();
    }

    public ReadinessSnapshot snapshot() {
        return currentSnapshot;
    }

    public boolean isJoinable() {
        return currentSnapshot.isJoinable();
    }

    public boolean shouldBlockLogins() {
        if (!config.enabled()) {
            return false;
        }
        ReadinessState st = currentSnapshot.state();
        if (st == ReadinessState.FAILED) {
            return true;
        }
        return st == ReadinessState.PENDING && config.blockLoginsUntilReady();
    }

    public String kickMessageTemplateForCurrentState() {
        ReadinessState st = currentSnapshot.state();
        if (st == ReadinessState.FAILED) {
            return config.failedKickMessage();
        }
        if (st == ReadinessState.PENDING) {
            return config.unreadyKickMessage();
        }
        return "";
    }

    public void markStopping() {
        synchronized (lock) {
            stopping = true;
        }
    }

    public boolean isStopping() {
        synchronized (lock) {
            return stopping;
        }
    }

    public boolean isServerLoaded() {
        synchronized (lock) {
            return serverLoaded;
        }
    }

    /**
     * Evaluate required plugins against the server's plugin manager.
     *
     * @param isPluginEnabled predicate returning {@code true} iff the named plugin exists and is enabled
     * @param postLoad        {@code true} once server startup/plugin loading has completed
     * @return updated snapshot
     */
    public ReadinessSnapshot evaluatePlugins(Predicate<String> isPluginEnabled, boolean postLoad) {
        ReadinessSnapshot transitionReady = null;
        ReadinessSnapshot transitionFailed = null;
        ReadinessSnapshot result;

        synchronized (lock) {
            ReadinessState currentState = currentSnapshot.state();
            if (currentState != ReadinessState.PENDING) {
                return currentSnapshot;
            }
            Set<String> stillMissing = new LinkedHashSet<String>();
            for (String required : config.requiredPlugins()) {
                boolean ok = isPluginEnabled != null && isPluginEnabled.test(required);
                if (!ok) {
                    stillMissing.add(required);
                }
            }
            missingPlugins.clear();
            missingPlugins.addAll(stillMissing);

            if (postLoad) {
                serverLoaded = true;
                if (!stillMissing.isEmpty()) {
                    String first = stillMissing.iterator().next();
                    String reason = stillMissing.size() == 1
                            ? "Required plugin not enabled: " + first
                            : "Required plugin not enabled: " + first
                                    + " (missing: " + joinNames(stillMissing) + ")";
                    currentSnapshot = new ReadinessSnapshot(
                            ReadinessState.FAILED,
                            reason,
                            missingPlugins,
                            pendingSignals);
                    transitionFailed = currentSnapshot;
                    result = currentSnapshot;
                } else if (pendingSignals.isEmpty()) {
                    currentSnapshot = new ReadinessSnapshot(
                            ReadinessState.READY,
                            "",
                            Collections.<String>emptySet(),
                            Collections.<String>emptySet());
                    transitionReady = currentSnapshot;
                    result = currentSnapshot;
                } else {
                    currentSnapshot = new ReadinessSnapshot(
                            ReadinessState.PENDING,
                            buildPendingReason(true, missingPlugins, pendingSignals),
                            missingPlugins,
                            pendingSignals);
                    result = currentSnapshot;
                }
            } else {
                if (serverLoaded && stillMissing.isEmpty() && pendingSignals.isEmpty()) {
                    currentSnapshot = new ReadinessSnapshot(
                            ReadinessState.READY,
                            "",
                            Collections.<String>emptySet(),
                            Collections.<String>emptySet());
                    transitionReady = currentSnapshot;
                    result = currentSnapshot;
                } else {
                    currentSnapshot = new ReadinessSnapshot(
                            ReadinessState.PENDING,
                            buildPendingReason(serverLoaded, missingPlugins, pendingSignals),
                            missingPlugins,
                            pendingSignals);
                    result = currentSnapshot;
                }
            }
        }

        dispatchCallbacks(transitionReady, transitionFailed);
        return result;
    }

    /**
     * Handle a runtime {@code PluginDisableEvent}. If a required plugin disables while the server
     * is not already shutting down, immediately trips {@link ReadinessState#FAILED}.
     */
    public ReadinessSnapshot onPluginDisabled(String pluginName) {
        if (Strings.isBlank(pluginName)) {
            return currentSnapshot;
        }
        String matched = requiredPluginsByLower.get(pluginName.trim().toLowerCase(Locale.ROOT));
        if (matched == null) {
            return currentSnapshot;
        }

        ReadinessSnapshot transitionFailed = null;
        ReadinessSnapshot result;
        synchronized (lock) {
            if (stopping || !config.enabled()) {
                return currentSnapshot;
            }
            ReadinessState currentState = currentSnapshot.state();
            if (currentState == ReadinessState.DISABLED || currentState == ReadinessState.FAILED) {
                return currentSnapshot;
            }
            missingPlugins.add(matched);
            currentSnapshot = new ReadinessSnapshot(
                    ReadinessState.FAILED,
                    "Required plugin disabled: " + matched,
                    missingPlugins,
                    pendingSignals);
            transitionFailed = currentSnapshot;
            result = currentSnapshot;
        }

        dispatchCallbacks(null, transitionFailed);
        return result;
    }

    /**
     * Mark a configured startup signal as satisfied. If server load has completed, all required
     * plugins are enabled, and no signals remain pending, immediately transitions to
     * {@link ReadinessState#READY}. Never reverses {@link ReadinessState#FAILED}.
     */
    public ReadinessSnapshot markReady(String signal) {
        String cleaned = ReadinessGateConfig.sanitizeName(signal);
        if (cleaned == null) {
            return currentSnapshot;
        }

        ReadinessSnapshot transitionReady = null;
        ReadinessSnapshot result;
        synchronized (lock) {
            if (!config.enabled()) {
                return currentSnapshot;
            }
            ReadinessState currentState = currentSnapshot.state();
            if (currentState == ReadinessState.DISABLED
                    || currentState == ReadinessState.FAILED
                    || currentState == ReadinessState.READY) {
                return currentSnapshot;
            }
            String matched = requiredSignalsByLower.get(cleaned.toLowerCase(Locale.ROOT));
            if (matched != null) {
                pendingSignals.remove(matched);
            }
            if (serverLoaded && missingPlugins.isEmpty() && pendingSignals.isEmpty()) {
                currentSnapshot = new ReadinessSnapshot(
                        ReadinessState.READY,
                        "",
                        Collections.<String>emptySet(),
                        Collections.<String>emptySet());
                transitionReady = currentSnapshot;
                result = currentSnapshot;
            } else {
                currentSnapshot = new ReadinessSnapshot(
                        ReadinessState.PENDING,
                        buildPendingReason(serverLoaded, missingPlugins, pendingSignals),
                        missingPlugins,
                        pendingSignals);
                result = currentSnapshot;
            }
        }

        dispatchCallbacks(transitionReady, null);
        return result;
    }

    /**
     * Immediately and irreversibly transition the readiness gate to {@link ReadinessState#FAILED}.
     */
    public ReadinessSnapshot failReadiness(String reason) {
        ReadinessSnapshot transitionFailed = null;
        ReadinessSnapshot result;
        synchronized (lock) {
            if (!config.enabled()) {
                return currentSnapshot;
            }
            ReadinessState currentState = currentSnapshot.state();
            if (currentState == ReadinessState.DISABLED || currentState == ReadinessState.FAILED) {
                return currentSnapshot;
            }
            String safeReason = Strings.sanitizeForLog(reason, MAX_REASON_LENGTH).trim();
            if (safeReason.isEmpty()) {
                safeReason = "Explicit readiness failure";
            }
            currentSnapshot = new ReadinessSnapshot(
                    ReadinessState.FAILED,
                    safeReason,
                    missingPlugins,
                    pendingSignals);
            transitionFailed = currentSnapshot;
            result = currentSnapshot;
        }

        dispatchCallbacks(null, transitionFailed);
        return result;
    }

    /**
     * Checks whether the startup timeout has elapsed while still {@link ReadinessState#PENDING}.
     */
    public ReadinessSnapshot checkTimeout() {
        ReadinessSnapshot transitionFailed = null;
        ReadinessSnapshot result;
        synchronized (lock) {
            if (currentSnapshot.state() != ReadinessState.PENDING) {
                return currentSnapshot;
            }
            long elapsedMs = Math.max(0L, clockMs.getAsLong() - startedAtMs);
            long timeoutMs = config.timeoutSeconds() * 1000L;
            if (elapsedMs < timeoutMs) {
                return currentSnapshot;
            }
            StringBuilder reason = new StringBuilder();
            reason.append("Readiness gate timed out after ").append(config.timeoutSeconds()).append("s");
            if (!missingPlugins.isEmpty()) {
                reason.append(" (missing plugins: ").append(joinNames(missingPlugins));
                if (!pendingSignals.isEmpty()) {
                    reason.append("; pending signals: ").append(joinNames(pendingSignals));
                }
                reason.append(')');
            } else if (!pendingSignals.isEmpty()) {
                reason.append(" (pending signals: ").append(joinNames(pendingSignals)).append(')');
            } else if (!serverLoaded) {
                reason.append(" (server load did not complete)");
            }
            currentSnapshot = new ReadinessSnapshot(
                    ReadinessState.FAILED,
                    reason.toString(),
                    missingPlugins,
                    pendingSignals);
            transitionFailed = currentSnapshot;
            result = currentSnapshot;
        }

        dispatchCallbacks(null, transitionFailed);
        return result;
    }

    private void dispatchCallbacks(ReadinessSnapshot readySnap, ReadinessSnapshot failedSnap) {
        if (listener == null) {
            return;
        }
        if (readySnap != null) {
            listener.onReady(readySnap);
        }
        if (failedSnap != null) {
            listener.onFailed(failedSnap);
        }
    }

    private static String buildPendingReason(
            boolean serverLoaded,
            Set<String> missingPlugins,
            Set<String> pendingSignals
    ) {
        if (!serverLoaded) {
            return "Waiting for server startup";
        }
        if (!missingPlugins.isEmpty()) {
            return "Waiting for required plugins: " + joinNames(missingPlugins);
        }
        if (!pendingSignals.isEmpty()) {
            return "Waiting for readiness signals: " + joinNames(pendingSignals);
        }
        return "Waiting for readiness checks";
    }

    private static String joinNames(Set<String> names) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String name : names) {
            if (!first) {
                sb.append(", ");
            }
            sb.append(name);
            first = false;
        }
        return sb.toString();
    }
}
