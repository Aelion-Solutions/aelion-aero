package com.aelion.aero.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.aelion.aero.common.control.ControlPlayerEntry;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class OnlineRosterTest {

    @Test
    void tracksJoinTelemetryAndRemovesOnQuitWithoutLeaks() {
        AtomicLong clock = new AtomicLong(1_735_000_000_000L);
        OnlineRoster roster = new OnlineRoster(clock::get, 100);

        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        roster.recordJoin(u1, "Steve", 34L, 767);
        clock.addAndGet(2_500L);
        roster.recordJoin(u2, "Alex", -1L, -1);

        assertEquals(2, roster.size());
        assertEquals(100, roster.maxPlayers());

        roster.updateTelemetry(u1, 18L, 767);
        List<ControlPlayerEntry> snap = roster.snapshot();
        assertEquals(2, snap.size());

        ControlPlayerEntry steve = snap.stream()
                .filter(e -> "Steve".equals(e.getName()))
                .findFirst()
                .orElseThrow(AssertionError::new);
        assertEquals(18L, steve.getPingMs());
        assertEquals(767, steve.getProtocolVersion());
        assertEquals(1_735_000_000_000L, steve.getConnectedAtEpochMs());

        ControlPlayerEntry alex = snap.stream()
                .filter(e -> "Alex".equals(e.getName()))
                .findFirst()
                .orElseThrow(AssertionError::new);
        assertEquals(-1L, alex.getPingMs());
        assertEquals(-1, alex.getProtocolVersion());
        assertEquals(1_735_000_002_500L, alex.getConnectedAtEpochMs());

        roster.recordQuit(u1);
        assertEquals(1, roster.size());
        roster.recordQuit(u2);
        assertEquals(0, roster.size());
        assertEquals(0, roster.snapshot().size());
    }
}
