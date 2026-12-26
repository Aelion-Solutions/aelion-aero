package com.aelion.aero.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Atomic, immutable snapshot of the fleet servers and groups fetched from the Aelion Cloud panel.
 *
 * <p>Delivered to listeners registered via {@link AeroFleetService#addFleetListener(java.util.function.Consumer)}
 * and returned by {@link AeroFleetService#snapshot()}.
 *
 * <p>Thread-safe: all fields are final and lists are unmodifiable defensive copies.
 */
public final class FleetSnapshot {

    private static final FleetSnapshot EMPTY = new FleetSnapshot(
            Collections.<FleetServerSnapshot>emptyList(),
            Collections.<FleetGroupSnapshot>emptyList(),
            0L
    );

    private final List<FleetServerSnapshot> servers;
    private final List<FleetGroupSnapshot> groups;
    private final long fetchedAtMillis;

    /**
     * Creates an immutable fleet snapshot.
     *
     * @param servers         fleet servers; {@code null} treated as empty
     * @param groups          fleet groups; {@code null} treated as empty
     * @param fetchedAtMillis epoch milliseconds when this snapshot was validated against the panel
     */
    public FleetSnapshot(
            List<FleetServerSnapshot> servers,
            List<FleetGroupSnapshot> groups,
            long fetchedAtMillis
    ) {
        this.servers = servers == null || servers.isEmpty()
                ? Collections.<FleetServerSnapshot>emptyList()
                : Collections.unmodifiableList(new ArrayList<FleetServerSnapshot>(servers));
        this.groups = groups == null || groups.isEmpty()
                ? Collections.<FleetGroupSnapshot>emptyList()
                : Collections.unmodifiableList(new ArrayList<FleetGroupSnapshot>(groups));
        this.fetchedAtMillis = Math.max(0L, fetchedAtMillis);
    }

    /**
     * Returns an empty snapshot with timestamp {@code 0}.
     *
     * @return empty fleet snapshot
     */
    public static FleetSnapshot empty() {
        return EMPTY;
    }

    /**
     * Unmodifiable list of fleet servers in this snapshot.
     *
     * @return servers, never {@code null}
     */
    public List<FleetServerSnapshot> servers() {
        return servers;
    }

    /**
     * Unmodifiable list of fleet groups in this snapshot.
     *
     * @return groups, never {@code null}
     */
    public List<FleetGroupSnapshot> groups() {
        return groups;
    }

    /**
     * Epoch milliseconds when this snapshot was last validated against the panel, or {@code 0}
     * if no snapshot has been fetched yet.
     *
     * @return epoch milliseconds
     */
    public long fetchedAtMillis() {
        return fetchedAtMillis;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof FleetSnapshot)) {
            return false;
        }
        FleetSnapshot that = (FleetSnapshot) o;
        return fetchedAtMillis == that.fetchedAtMillis
                && Objects.equals(servers, that.servers)
                && Objects.equals(groups, that.groups);
    }

    @Override
    public int hashCode() {
        return Objects.hash(servers, groups, Long.valueOf(fetchedAtMillis));
    }
}
