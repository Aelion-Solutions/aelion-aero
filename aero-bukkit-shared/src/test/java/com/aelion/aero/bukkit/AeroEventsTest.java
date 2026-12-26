package com.aelion.aero.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.api.FleetSnapshot;
import com.aelion.aero.bukkit.event.AeroDrainEvent;
import com.aelion.aero.bukkit.event.AeroFleetUpdateEvent;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class AeroEventsTest {

    @Test
    void fleetUpdateEventExposesImmutableSnapshotFieldsAndIsSync() {
        FleetServerSnapshot srv = new FleetServerSnapshot(
                "s1", "lobby-1", "running", "paper", "online", 5, 50,
                "g1", "Lobby", true, "lobby-1", "Welcome", "LOBBY");
        FleetGroupSnapshot grp = new FleetGroupSnapshot(
                "g1", "Lobby", "running", 5, 50, 1, "online", Collections.singletonList(srv));
        FleetSnapshot snap = new FleetSnapshot(
                Collections.singletonList(srv),
                Collections.singletonList(grp),
                1_700_000_000_000L);

        AeroFleetUpdateEvent event = new AeroFleetUpdateEvent(snap);
        assertFalse(event.isAsynchronous());
        assertSame(AeroFleetUpdateEvent.getHandlerList(), event.getHandlers());
        assertEquals(1_700_000_000_000L, event.getFetchedAtMillis());
        assertEquals(1, event.getServers().size());
        assertEquals("LOBBY", event.getServers().get(0).customState());
        assertEquals(1, event.getGroups().size());
        assertSame(snap, event.getSnapshot());
        assertThrows(UnsupportedOperationException.class, () -> event.getServers().clear());
        assertThrows(UnsupportedOperationException.class, () -> event.getGroups().clear());
    }

    @Test
    void drainEventExposesDrainMetadataAndIsSync() {
        AeroDrainEvent enter = new AeroDrainEvent(true, "rolling deploy", 15, "lobby");
        assertFalse(enter.isAsynchronous());
        assertSame(AeroDrainEvent.getHandlerList(), enter.getHandlers());
        assertTrue(enter.isDraining());
        assertEquals("rolling deploy", enter.getReason());
        assertEquals(15, enter.getCountdownSeconds());
        assertEquals("lobby", enter.getTargetGroup());

        AeroDrainEvent exit = new AeroDrainEvent(false, null, -5, null);
        assertFalse(exit.isDraining());
        assertEquals("", exit.getReason());
        assertEquals(0, exit.getCountdownSeconds());
        assertNull(exit.getTargetGroup());
    }
}
