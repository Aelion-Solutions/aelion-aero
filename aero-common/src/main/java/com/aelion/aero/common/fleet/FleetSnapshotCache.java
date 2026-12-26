package com.aelion.aero.common.fleet;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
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
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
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
    private static final long WARN_COOLDOWN_MS = 30_000L;

    private final Supplier<AeroConfig> configSupplier;
    private final Function<AeroConfig, PanelClient> clientFactory;
    private final BiConsumer<String, Throwable> warn;
    private final long periodMs;

    private final AtomicBoolean refreshInFlight = new AtomicBoolean(false);
    private final AtomicReference<Snapshot> snapshotRef = new AtomicReference<Snapshot>(Snapshot.EMPTY);
    private final AtomicReference<ScheduledFuture<?>> periodicRef = new AtomicReference<ScheduledFuture<?>>();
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
     * Last successful server snapshot. Never triggers HTTP.
     */
    public List<FleetServerSnapshot> listServers() {
        return snapshotRef.get().servers;
    }

    /**
     * Last successful group snapshot. Never triggers HTTP.
     */
    public List<FleetGroupSnapshot> listGroups() {
        return snapshotRef.get().groups;
    }

    /**
     * Epoch millis when the current snapshot was last validated (200 or 304), or {@code 0} if never.
     */
    public long lastFetchedAtMs() {
        return snapshotRef.get().fetchedAtMs;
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
            ConditionalListResult<ServerInfoResponse> serverResult =
                    client.listServersConditional(prev.serversEtag);
            ConditionalListResult<GroupInfoResponse> groupResult =
                    client.listGroupsConditional(prev.groupsEtag);

            List<FleetServerSnapshot> nextServers = serverResult.isNotModified()
                    ? prev.servers
                    : mapServers(serverResult.items());
            List<FleetGroupSnapshot> nextGroups = groupResult.isNotModified()
                    ? prev.groups
                    : mapGroups(groupResult.items());
            String nextServersEtag = serverResult.etag();
            String nextGroupsEtag = groupResult.etag();

            snapshotRef.set(new Snapshot(
                    nextServers,
                    nextGroups,
                    System.currentTimeMillis(),
                    nextServersEtag,
                    nextGroupsEtag
            ));
            this.lastError = null;
            this.consecutiveFailures = 0;
            this.nextAllowedScheduledAttemptAtMs = 0L;
        } catch (PanelNotConfiguredException e) {
            lastError = "Aero panel not configured";
        } catch (PanelApiException e) {
            lastError = "Panel HTTP " + e.statusCode() + ": " + e.getMessage();
            recordFailure("Fleet refresh failed: " + lastError, null);
        } catch (RuntimeException e) {
            lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            recordFailure("Fleet refresh failed", e);
        } finally {
            refreshInFlight.set(false);
        }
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
                r.getMotd()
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
                            m.getMotd()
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
                Collections.<FleetServerSnapshot>emptyList(),
                Collections.<FleetGroupSnapshot>emptyList(),
                0L,
                null,
                null
        );

        final List<FleetServerSnapshot> servers;
        final List<FleetGroupSnapshot> groups;
        final long fetchedAtMs;
        final String serversEtag;
        final String groupsEtag;

        Snapshot(
                List<FleetServerSnapshot> servers,
                List<FleetGroupSnapshot> groups,
                long fetchedAtMs,
                String serversEtag,
                String groupsEtag
        ) {
            this.servers = servers;
            this.groups = groups;
            this.fetchedAtMs = fetchedAtMs;
            this.serversEtag = serversEtag;
            this.groupsEtag = groupsEtag;
        }
    }
}
