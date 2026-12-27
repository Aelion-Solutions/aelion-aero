package com.aelion.aero.common.fleet;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.api.FleetSnapshot;
import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.api.ConditionalListResult;
import com.aelion.aero.common.api.GroupInfoResponse;
import com.aelion.aero.common.api.PanelApiException;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelNotConfiguredException;
import com.aelion.aero.common.api.ServerInfoResponse;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.util.Strings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Stale-while-revalidate fleet snapshots with ETag conditional polling and exponential backoff on
 * panel outages. {@link #listServers()} / {@link #listGroups()} never perform I/O and read from a
 * single atomic snapshot reference. {@link #refresh()} is blocking and single-flight.
 */
public final class FleetSnapshotCache {

    public static final long DEFAULT_PERIOD_MS = 2_000L;
    public static final long MAX_BACKOFF_MS = 30_000L;
    public static final int MAX_LISTENERS = 128;
    private static final long WARN_COOLDOWN_MS = 30_000L;
    private static final int LISTENER_QUEUE_CAPACITY = 64;

    private final Supplier<AeroConfig> configSupplier;
    private final Function<AeroConfig, PanelClient> clientFactory;
    private final BiConsumer<String, Throwable> warn;
    private final long periodMs;

    private final AtomicBoolean refreshInFlight = new AtomicBoolean(false);
    private final AtomicReference<Snapshot> snapshotRef = new AtomicReference<Snapshot>(Snapshot.EMPTY);
    private final AtomicReference<ScheduledFuture<?>> periodicRef = new AtomicReference<ScheduledFuture<?>>();
    private final CopyOnWriteArrayList<Consumer<FleetSnapshot>> listeners =
            new CopyOnWriteArrayList<Consumer<FleetSnapshot>>();
    private final AtomicReference<ExecutorService> listenerExecutorRef =
            new AtomicReference<ExecutorService>();
    private final AtomicLong totalConditionalRequests = new AtomicLong(0L);
    private final AtomicLong etagNotModifiedCount = new AtomicLong(0L);
    private volatile long lastRttMillis = -1L;
    private volatile String lastError;
    private volatile int consecutiveFailures;
    private volatile long nextAllowedScheduledAttemptAtMs;
    private volatile long lastWarnAtMs;

    public FleetSnapshotCache(
            Supplier<AeroConfig> configSupplier,
            Function<AeroConfig, PanelClient> clientFactory,
            BiConsumer<String, Throwable> warn
    ) {
        this(configSupplier, clientFactory, warn, DEFAULT_PERIOD_MS);
    }

    public FleetSnapshotCache(
            Supplier<AeroConfig> configSupplier,
            Function<AeroConfig, PanelClient> clientFactory,
            BiConsumer<String, Throwable> warn,
            long periodMs
    ) {
        this.configSupplier = configSupplier;
        this.clientFactory = clientFactory;
        this.warn = warn == null
                ? new BiConsumer<String, Throwable>() {
                    @Override
                    public void accept(String message, Throwable thrown) {
                    }
                }
                : warn;
        this.periodMs = Math.max(500L, periodMs);
    }

    /**
     * Last successful atomic fleet snapshot. Never triggers HTTP.
     */
    public FleetSnapshot snapshot() {
        return snapshotRef.get().fleetSnapshot;
    }

    /**
     * Last successful server snapshot. Never triggers HTTP.
     */
    public List<FleetServerSnapshot> listServers() {
        return snapshotRef.get().fleetSnapshot.servers();
    }

    /**
     * Last successful group snapshot. Never triggers HTTP.
     */
    public List<FleetGroupSnapshot> listGroups() {
        return snapshotRef.get().fleetSnapshot.groups();
    }

    /**
     * Epoch millis when the current snapshot was last validated (200 or 304), or {@code 0} if never.
     */
    public long lastFetchedAtMs() {
        return snapshotRef.get().fleetSnapshot.fetchedAtMillis();
    }

    public long totalConditionalRequests() {
        return totalConditionalRequests.get();
    }

    public long etagNotModifiedCount() {
        return etagNotModifiedCount.get();
    }

    /**
     * ETag 304 hit ratio in {@code [0.0, 1.0]}, or {@code -1.0} if no conditional polls completed yet.
     */
    public double etagHitRatio() {
        long total = totalConditionalRequests.get();
        if (total <= 0L) {
            return -1.0;
        }
        return (double) etagNotModifiedCount.get() / (double) total;
    }

    /**
     * Last measured round-trip time of a fleet refresh in milliseconds, or {@code -1} if never measured.
     */
    public long lastRttMillis() {
        return lastRttMillis;
    }

    /**
     * Register a listener invoked whenever a non-304 refresh produces a changed fleet snapshot.
     * Bounded to {@link #MAX_LISTENERS} to prevent unbounded memory/CPU amplification.
     */
    public void addListener(Consumer<FleetSnapshot> listener) {
        if (listener == null) {
            return;
        }
        if (listeners.contains(listener)) {
            return;
        }
        if (listeners.size() >= MAX_LISTENERS) {
            throw new IllegalStateException("Maximum fleet snapshot listeners reached (" + MAX_LISTENERS + ")");
        }
        listeners.addIfAbsent(listener);
    }

    /**
     * Remove a previously registered fleet snapshot listener.
     */
    public void removeListener(Consumer<FleetSnapshot> listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public String lastError() {
        return lastError;
    }

    int consecutiveFailures() {
        return consecutiveFailures;
    }

    /**
     * Blocking panel round-trip. Concurrent callers are dropped (single-flight). Must not run
     * on the Bukkit primary thread.
     */
    public void refresh() {
        doRefresh(false);
    }

    void scheduledRefresh() {
        doRefresh(true);
    }

    private void doRefresh(boolean honorBackoff) {
        long now = System.currentTimeMillis();
        if (honorBackoff && now < nextAllowedScheduledAttemptAtMs) {
            return;
        }
        AeroConfig config = configSupplier.get();
        if (config == null || !config.isPanelConfigured()) {
            lastError = "Aero panel not configured";
            return;
        }
        if (!refreshInFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            PanelClient client = clientFactory.apply(config);
            if (client == null) {
                lastError = "Aero panel client unavailable";
                return;
            }
            Snapshot prev = snapshotRef.get();
            long startNanos = System.nanoTime();
            ConditionalListResult<ServerInfoResponse> serverResult =
                    client.listServersConditional(prev.serversEtag);
            ConditionalListResult<GroupInfoResponse> groupResult =
                    client.listGroupsConditional(prev.groupsEtag);
            long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            this.lastRttMillis = elapsedMs;

            totalConditionalRequests.addAndGet(2L);
            if (serverResult.isNotModified()) {
                etagNotModifiedCount.incrementAndGet();
            }
            if (groupResult.isNotModified()) {
                etagNotModifiedCount.incrementAndGet();
            }

            List<FleetServerSnapshot> prevServers = prev.fleetSnapshot.servers();
            List<FleetGroupSnapshot> prevGroups = prev.fleetSnapshot.groups();
            List<FleetServerSnapshot> nextServers = serverResult.isNotModified()
                    ? prevServers
                    : mapServers(serverResult.items());
            List<FleetGroupSnapshot> nextGroups = groupResult.isNotModified()
                    ? prevGroups
                    : mapGroups(groupResult.items());
            String nextServersEtag = serverResult.etag();
            String nextGroupsEtag = groupResult.etag();

            boolean initialFetch = prev.fleetSnapshot.fetchedAtMillis() == 0L;
            boolean serversChanged = !serverResult.isNotModified()
                    && (initialFetch || !nextServers.equals(prevServers));
            boolean groupsChanged = !groupResult.isNotModified()
                    && (initialFetch || !nextGroups.equals(prevGroups));
            boolean changed = serversChanged || groupsChanged;

            FleetSnapshot published = new FleetSnapshot(
                    nextServers,
                    nextGroups,
                    System.currentTimeMillis()
            );
            snapshotRef.set(new Snapshot(
                    published,
                    nextServersEtag,
                    nextGroupsEtag
            ));
            this.lastError = null;
            this.consecutiveFailures = 0;
            this.nextAllowedScheduledAttemptAtMs = 0L;

            if (changed) {
                notifyListeners(published);
            }
        } catch (PanelNotConfiguredException e) {
            lastError = "Aero panel not configured";
        } catch (PanelApiException e) {
            lastError = "Panel HTTP " + e.statusCode() + ": " + Strings.sanitizeForLog(e.getMessage(), 200);
            recordFailure("Fleet refresh failed: " + lastError, null);
        } catch (IllegalArgumentException e) {
            // Clear cached ETags if a header/argument error occurs so polling can never wedge.
            Snapshot cur = snapshotRef.get();
            snapshotRef.set(new Snapshot(cur.fleetSnapshot, null, null));
            lastError = e.getMessage() == null
                    ? e.getClass().getSimpleName()
                    : Strings.sanitizeForLog(e.getMessage(), 200);
            recordFailure("Fleet refresh failed (cleared cached ETags)", e);
        } catch (RuntimeException e) {
            lastError = e.getMessage() == null
                    ? e.getClass().getSimpleName()
                    : Strings.sanitizeForLog(e.getMessage(), 200);
            recordFailure("Fleet refresh failed", e);
        } finally {
            refreshInFlight.set(false);
        }
    }

    private void notifyListeners(final FleetSnapshot published) {
        if (listeners.isEmpty()) {
            return;
        }
        ExecutorService exec = listenerExecutorRef.get();
        for (final Consumer<FleetSnapshot> listener : listeners) {
            if (exec != null && !exec.isShutdown()) {
                try {
                    exec.execute(new Runnable() {
                        @Override
                        public void run() {
                            invokeListenerSafely(listener, published);
                        }
                    });
                } catch (RuntimeException ignored) {
                    // Executor shutting down or saturated; never block AeroIo.
                }
            } else {
                invokeListenerSafely(listener, published);
            }
        }
    }

    private void invokeListenerSafely(Consumer<FleetSnapshot> listener, FleetSnapshot published) {
        try {
            listener.accept(published);
        } catch (VirtualMachineError fatal) {
            throw fatal;
        } catch (Throwable t) {
            warn.accept("Fleet snapshot listener threw an exception", t);
        }
    }

    private static ExecutorService newListenerExecutor() {
        final AtomicInteger ids = new AtomicInteger(1);
        ThreadFactory factory = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "aero-fleet-listener-" + ids.getAndIncrement());
                t.setDaemon(true);
                return t;
            }
        };
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                1,
                2,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(LISTENER_QUEUE_CAPACITY),
                factory,
                new ThreadPoolExecutor.DiscardOldestPolicy()
        );
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private void recordFailure(String message, Throwable thrown) {
        long now = System.currentTimeMillis();
        int failures = ++consecutiveFailures;
        int shift = Math.min(failures, 4);
        long backoffMs = Math.min(MAX_BACKOFF_MS, periodMs << shift);
        nextAllowedScheduledAttemptAtMs = now + backoffMs;
        if (failures == 1 || (now - lastWarnAtMs) >= WARN_COOLDOWN_MS) {
            lastWarnAtMs = now;
            warn.accept(message + " (backoff " + (backoffMs / 1000L) + "s, failures=" + failures + ")", thrown);
        }
    }

    public synchronized void start(AeroIo io) {
        stop();
        if (io == null) {
            return;
        }
        listenerExecutorRef.set(newListenerExecutor());
        ScheduledFuture<?> future = io.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                scheduledRefresh();
            }
        }, 0L, periodMs, TimeUnit.MILLISECONDS);
        periodicRef.set(future);
    }

    public synchronized void stop() {
        ScheduledFuture<?> existing = periodicRef.getAndSet(null);
        if (existing != null) {
            existing.cancel(false);
        }
        ExecutorService exec = listenerExecutorRef.getAndSet(null);
        if (exec != null) {
            exec.shutdownNow();
        }
    }

    public static List<FleetServerSnapshot> mapServers(List<ServerInfoResponse> responses) {
        if (responses == null || responses.isEmpty()) {
            return Collections.emptyList();
        }
        List<FleetServerSnapshot> out = new ArrayList<FleetServerSnapshot>(responses.size());
        for (ServerInfoResponse r : responses) {
            out.add(mapServer(r));
        }
        return Collections.unmodifiableList(out);
    }

    public static FleetServerSnapshot mapServer(ServerInfoResponse r) {
        String proxy = Strings.isBlank(r.getProxyName()) ? r.getName() : r.getProxyName();
        boolean joinable = r.isJoinable() && !r.isDraining();
        return new FleetServerSnapshot(
                r.getId(),
                r.getName(),
                r.getStatus(),
                r.getSoftware(),
                r.getLiveStatus(),
                r.getCurrentPlayers(),
                r.getMaxPlayers(),
                r.getGroupId(),
                r.getGroupName(),
                joinable,
                proxy,
                r.getMotd(),
                r.getCustomState(),
                r.getGameGroup(),
                r.getMapName()
        );
    }

    public static List<FleetGroupSnapshot> mapGroups(List<GroupInfoResponse> responses) {
        if (responses == null || responses.isEmpty()) {
            return Collections.emptyList();
        }
        List<FleetGroupSnapshot> out = new ArrayList<FleetGroupSnapshot>(responses.size());
        for (GroupInfoResponse g : responses) {
            List<FleetServerSnapshot> members = new ArrayList<FleetServerSnapshot>();
            if (g.getMembers() != null) {
                for (GroupInfoResponse.GroupMemberInfo m : g.getMembers()) {
                    String proxy = Strings.isBlank(m.getProxyName()) ? m.getName() : m.getProxyName();
                    boolean joinable = m.isJoinable() && !m.isDraining();
                    members.add(new FleetServerSnapshot(
                            m.getId(),
                            m.getName(),
                            null,
                            null,
                            m.getLiveStatus(),
                            m.getCurrentPlayers(),
                            m.getMaxPlayers(),
                            g.getId(),
                            g.getName(),
                            joinable,
                            proxy,
                            m.getMotd(),
                            m.getCustomState(),
                            m.getGameGroup(),
                            m.getMapName()
                    ));
                }
            }
            out.add(new FleetGroupSnapshot(
                    g.getId(),
                    g.getName(),
                    g.getStatus(),
                    g.getCurrentPlayers(),
                    g.getMaxPlayers(),
                    g.getMemberCount(),
                    g.getLiveStatus(),
                    members
            ));
        }
        return Collections.unmodifiableList(out);
    }

    private static final class Snapshot {
        static final Snapshot EMPTY = new Snapshot(
                FleetSnapshot.empty(),
                null,
                null
        );

        final FleetSnapshot fleetSnapshot;
        final String serversEtag;
        final String groupsEtag;

        Snapshot(
                FleetSnapshot fleetSnapshot,
                String serversEtag,
                String groupsEtag
        ) {
            this.fleetSnapshot = fleetSnapshot;
            this.serversEtag = serversEtag;
            this.groupsEtag = groupsEtag;
        }
    }
}
