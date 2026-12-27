package com.aelion.aero.common.readiness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.common.config.ReadinessGateConfig;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ReadinessGateTest {

    @Test
    void disabledGateIsTransparentPassthrough() {
        AtomicInteger readyCalls = new AtomicInteger();
        AtomicInteger failedCalls = new AtomicInteger();
        ReadinessGate gate = new ReadinessGate(
                ReadinessGateConfig.disabled(),
                new ReadinessGate.Listener() {
                    @Override
                    public void onReady(ReadinessSnapshot snapshot) {
                        readyCalls.incrementAndGet();
                    }

                    @Override
                    public void onFailed(ReadinessSnapshot snapshot) {
                        failedCalls.incrementAndGet();
                    }
                });

        assertFalse(gate.isEnabled());
        assertEquals(ReadinessState.DISABLED, gate.state());
        assertTrue(gate.isJoinable());
        assertFalse(gate.shouldBlockLogins());

        gate.evaluatePlugins(name -> false, true);
        gate.onPluginDisabled("Vault");
        gate.markReady("anything");
        gate.failReadiness("boom");
        gate.checkTimeout();

        assertEquals(ReadinessState.DISABLED, gate.state());
        assertTrue(gate.isJoinable());
        assertEquals(0, readyCalls.get());
        assertEquals(0, failedCalls.get());
    }

    @Test
    void enabledGateStartsPendingAndFailsImmediatelyOnMissingPluginPostLoad() {
        AtomicLong clock = new AtomicLong(1_000L);
        AtomicReference<ReadinessSnapshot> failedSnap = new AtomicReference<ReadinessSnapshot>();
        AtomicInteger readyCalls = new AtomicInteger();

        ReadinessGateConfig cfg = new ReadinessGateConfig(
                true,
                Arrays.asList("Vault", "LuckPerms"),
                Collections.<String>emptyList(),
                60,
                ReadinessGateConfig.ActionOnFailure.SHUTDOWN,
                true,
                null,
                null);

        ReadinessGate gate = new ReadinessGate(cfg, clock::get, new ReadinessGate.Listener() {
            @Override
            public void onReady(ReadinessSnapshot snapshot) {
                readyCalls.incrementAndGet();
            }

            @Override
            public void onFailed(ReadinessSnapshot snapshot) {
                failedSnap.set(snapshot);
            }
        });

        // Fail-closed from tick 0
        assertEquals(ReadinessState.PENDING, gate.state());
        assertFalse(gate.isJoinable());
        assertTrue(gate.shouldBlockLogins());
        assertEquals(new HashSet<String>(Arrays.asList("Vault", "LuckPerms")), gate.snapshot().missingPlugins());

        // Pre-load check updates missingPlugins without prematurely failing
        gate.evaluatePlugins("Vault"::equals, false);
        assertEquals(ReadinessState.PENDING, gate.state());
        assertEquals(Collections.singleton("LuckPerms"), gate.snapshot().missingPlugins());

        // Post-load check fails IMMEDIATELY without waiting 60s for timeout
        ReadinessSnapshot snap = gate.evaluatePlugins("Vault"::equals, true);
        assertEquals(ReadinessState.FAILED, snap.state());
        assertEquals("Required plugin not enabled: LuckPerms", snap.reason());
        assertEquals(Collections.singleton("LuckPerms"), snap.missingPlugins());
        assertFalse(gate.isJoinable());
        assertTrue(gate.shouldBlockLogins());
        assertEquals(0, readyCalls.get());
        assertEquals(snap, failedSnap.get());
    }

    @Test
    void waitsForAllSignalsAndRequiredPluginsThenTransitionsToReady() {
        AtomicInteger readyCalls = new AtomicInteger();
        AtomicInteger failedCalls = new AtomicInteger();
        ReadinessGateConfig cfg = new ReadinessGateConfig(
                true,
                Collections.singletonList("Vault"),
                Arrays.asList("worlds-loaded", "arena-ready"),
                60,
                ReadinessGateConfig.ActionOnFailure.SHUTDOWN,
                true,
                null,
                null);

        ReadinessGate gate = new ReadinessGate(cfg, new ReadinessGate.Listener() {
            @Override
            public void onReady(ReadinessSnapshot snapshot) {
                readyCalls.incrementAndGet();
            }

            @Override
            public void onFailed(ReadinessSnapshot snapshot) {
                failedCalls.incrementAndGet();
            }
        });

        // Signal received before ServerLoadEvent is remembered
        gate.markReady("worlds-loaded");
        assertEquals(ReadinessState.PENDING, gate.state());
        assertEquals(Collections.singleton("arena-ready"), gate.snapshot().pendingSignals());

        // Server finishes loading with Vault enabled, still waiting on arena-ready
        gate.evaluatePlugins("Vault"::equals, true);
        assertEquals(ReadinessState.PENDING, gate.state());
        assertTrue(gate.snapshot().missingPlugins().isEmpty());
        assertEquals(Collections.singleton("arena-ready"), gate.snapshot().pendingSignals());
        assertEquals(0, readyCalls.get());

        // Unknown signal does not flip READY
        gate.markReady("unrelated-signal");
        assertEquals(ReadinessState.PENDING, gate.state());

        // Final required signal flips READY immediately
        ReadinessSnapshot ready = gate.markReady("ARENA-READY");
        assertEquals(ReadinessState.READY, ready.state());
        assertEquals("", ready.reason());
        assertTrue(ready.missingPlugins().isEmpty());
        assertTrue(ready.pendingSignals().isEmpty());
        assertTrue(gate.isJoinable());
        assertFalse(gate.shouldBlockLogins());
        assertEquals(1, readyCalls.get());
        assertEquals(0, failedCalls.get());
    }

    @Test
    void pluginDisableTripsFailedUnlessStopping() {
        AtomicReference<ReadinessSnapshot> failedSnap = new AtomicReference<ReadinessSnapshot>();
        ReadinessGateConfig cfg = new ReadinessGateConfig(
                true,
                Collections.singletonList("CorePlugin"),
                Collections.<String>emptyList(),
                60,
                ReadinessGateConfig.ActionOnFailure.SHUTDOWN,
                true,
                null,
                null);

        ReadinessGate gate = new ReadinessGate(cfg, new ReadinessGate.Listener() {
            @Override
            public void onReady(ReadinessSnapshot snapshot) {
            }

            @Override
            public void onFailed(ReadinessSnapshot snapshot) {
                failedSnap.set(snapshot);
            }
        });

        gate.evaluatePlugins("CorePlugin"::equals, true);
        assertEquals(ReadinessState.READY, gate.state());

        // Unrelated plugin disabling does nothing
        gate.onPluginDisabled("OtherPlugin");
        assertEquals(ReadinessState.READY, gate.state());

        // Required plugin disabling trips FAILED immediately
        ReadinessSnapshot failed = gate.onPluginDisabled("coreplugin");
        assertEquals(ReadinessState.FAILED, failed.state());
        assertEquals("Required plugin disabled: CorePlugin", failed.reason());
        assertEquals(failed, failedSnap.get());

        // Separate gate where server is stopping ignores PluginDisableEvent
        AtomicInteger stoppingFailures = new AtomicInteger();
        ReadinessGate stoppingGate = new ReadinessGate(cfg, new ReadinessGate.Listener() {
            @Override
            public void onReady(ReadinessSnapshot snapshot) {
            }

            @Override
            public void onFailed(ReadinessSnapshot snapshot) {
                stoppingFailures.incrementAndGet();
            }
        });
        stoppingGate.evaluatePlugins("CorePlugin"::equals, true);
        stoppingGate.markStopping();
        stoppingGate.onPluginDisabled("CorePlugin");
        assertEquals(ReadinessState.READY, stoppingGate.state());
        assertEquals(0, stoppingFailures.get());
    }

    @Test
    void failReadinessIsImmediateAndIrreversible() {
        AtomicInteger failedCalls = new AtomicInteger();
        AtomicInteger readyCalls = new AtomicInteger();
        ReadinessGateConfig cfg = new ReadinessGateConfig(
                true,
                Collections.singletonList("Vault"),
                Collections.singletonList("init"),
                60,
                ReadinessGateConfig.ActionOnFailure.BLOCK,
                true,
                null,
                null);

        ReadinessGate gate = new ReadinessGate(cfg, new ReadinessGate.Listener() {
            @Override
            public void onReady(ReadinessSnapshot snapshot) {
                readyCalls.incrementAndGet();
            }

            @Override
            public void onFailed(ReadinessSnapshot snapshot) {
                failedCalls.incrementAndGet();
            }
        });

        ReadinessSnapshot failed = gate.failReadiness("Database migration failed\nline2");
        assertEquals(ReadinessState.FAILED, failed.state());
        assertEquals("Database migration failed line2", failed.reason());
        assertEquals(1, failedCalls.get());

        // Subsequent markReady, evaluatePlugins, or failReadiness cannot flip state or overwrite reason
        gate.markReady("init");
        gate.evaluatePlugins("Vault"::equals, true);
        gate.failReadiness("second failure");
        assertEquals(ReadinessState.FAILED, gate.state());
        assertEquals("Database migration failed line2", gate.snapshot().reason());
        assertEquals(0, readyCalls.get());
        assertEquals(1, failedCalls.get());
    }

    @Test
    void timeoutTripsFailedListingMissingPluginsAndPendingSignals() {
        AtomicLong clock = new AtomicLong(10_000L);
        AtomicReference<ReadinessSnapshot> failedSnap = new AtomicReference<ReadinessSnapshot>();
        ReadinessGateConfig cfg = new ReadinessGateConfig(
                true,
                Collections.singletonList("Vault"),
                Collections.singletonList("arena-ready"),
                15,
                ReadinessGateConfig.ActionOnFailure.SHUTDOWN,
                true,
                null,
                null);

        ReadinessGate gate = new ReadinessGate(cfg, clock::get, new ReadinessGate.Listener() {
            @Override
            public void onReady(ReadinessSnapshot snapshot) {
            }

            @Override
            public void onFailed(ReadinessSnapshot snapshot) {
                failedSnap.set(snapshot);
            }
        });

        clock.addAndGet(14_999L);
        gate.checkTimeout();
        assertEquals(ReadinessState.PENDING, gate.state());

        clock.addAndGet(1L);
        ReadinessSnapshot timedOut = gate.checkTimeout();
        assertEquals(ReadinessState.FAILED, timedOut.state());
        assertTrue(timedOut.reason().contains("15s"));
        assertTrue(timedOut.reason().contains("Vault"));
        assertTrue(timedOut.reason().contains("arena-ready"));
        assertEquals(timedOut, failedSnap.get());
    }
}
