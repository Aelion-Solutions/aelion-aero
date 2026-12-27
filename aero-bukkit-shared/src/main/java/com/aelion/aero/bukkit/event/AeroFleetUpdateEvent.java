package com.aelion.aero.bukkit.event;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.api.FleetSnapshot;
import com.aelion.aero.common.security.ApiWhitelistGuard;
import java.util.List;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * Fired on the Bukkit/Paper primary thread whenever Aero receives a non-304 changed fleet snapshot
 * from the Aelion Cloud panel.
 *
 * <p>First-party and game plugins can listen to this event to react immediately to server/group
 * status, player count, MOTD, or custom game-state changes without polling.
 */
public final class AeroFleetUpdateEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final FleetSnapshot snapshot;

    public AeroFleetUpdateEvent(FleetSnapshot snapshot) {
        super(false);
        ApiWhitelistGuard.requireInternalAeroCaller("AeroFleetUpdateEvent.<init>");
        this.snapshot = snapshot == null ? FleetSnapshot.empty() : snapshot;
    }

    /**
     * Unmodifiable list of fleet servers in the updated snapshot.
     */
    public List<FleetServerSnapshot> getServers() {
        return snapshot.servers();
    }

    /**
     * Unmodifiable list of fleet groups in the updated snapshot.
     */
    public List<FleetGroupSnapshot> getGroups() {
        return snapshot.groups();
    }

    /**
     * Epoch milliseconds when this snapshot was validated against the panel.
     */
    public long getFetchedAtMillis() {
        return snapshot.fetchedAtMillis();
    }

    /**
     * Underlying atomic immutable fleet snapshot.
     */
    public FleetSnapshot getSnapshot() {
        return snapshot;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
