package com.aelion.aero.common.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class SlotReservationsTest {

    private final AtomicLong clock = new AtomicLong(1_000L);
    private final SlotReservations slots = new SlotReservations(clock::get, 5_000L);
    private final UUID anna = UUID.randomUUID();
    private final UUID ben = UUID.randomUUID();

    @Test
    void holdsOneSlotPerPlayerUntilEachIsReleased() {
        assertEquals("Sky-1", slots.reserve(Arrays.asList(anna, ben), held -> "Sky-1"));
        assertEquals(Collections.singletonMap("sky-1", 2), slots.counts());

        slots.arrived(anna, "sky-1");
        assertEquals(Collections.singletonMap("sky-1", 1), slots.counts());
        slots.disconnected(ben);
        assertTrue(slots.counts().isEmpty());
    }

    @Test
    void holdsNothingWhenNoServerIsPicked() {
        assertNull(slots.reserve(Collections.singleton(anna), held -> null));
        assertTrue(slots.counts().isEmpty());
    }

    @Test
    void rejectedDoubleClickKeepsTheSlotOfTheRunningAttempt() {
        slots.reserve(anna, "sky-1");
        slots.reserve(anna, "sky-1");
        assertEquals(Collections.singletonMap("sky-1", 1), slots.counts());

        slots.failed(anna, "sky-1");
        assertEquals(Collections.singletonMap("sky-1", 1), slots.counts());
        slots.failed(anna, "sky-1");
        assertTrue(slots.counts().isEmpty());
    }

    @Test
    void rejectedSecondTargetDoesNotTouchTheFirst() {
        slots.reserve(anna, "sky-1");
        slots.reserve(anna, "sky-2");

        slots.failed(anna, "sky-2");

        assertEquals(Collections.singletonMap("sky-1", 1), slots.counts());
    }

    @Test
    void ownSlotDoesNotBlockTheSamePlayer() {
        slots.reserve(anna, "sky-1");
        slots.reserve(Collections.singleton(anna), held -> {
            assertTrue(held.isEmpty());
            return "sky-1";
        });
        assertEquals(Collections.singletonMap("sky-1", 1), slots.counts());
    }

    @Test
    void unreportedTransfersExpire() {
        slots.reserve(anna, "sky-1");
        assertTrue(slots.holds(anna, "Sky-1"));
        assertFalse(slots.holds(anna, "sky-2"));
        clock.addAndGet(4_999L);
        assertEquals(1, slots.counts().size());
        clock.addAndGet(1L);
        assertFalse(slots.holds(anna, "sky-1"));
        assertTrue(slots.counts().isEmpty());
    }

    @Test
    void simultaneousTransfersNeverShareTheLastSlots() throws Exception {
        int capacity = 3;
        int players = 32;
        AtomicInteger placed = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int i = 0; i < players; i++) {
                pool.execute(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    String server = slots.reserve(Collections.singleton(UUID.randomUUID()),
                            held -> held.getOrDefault("sky-1", 0) < capacity ? "sky-1" : null);
                    if (server != null) {
                        placed.incrementAndGet();
                    }
                });
            }
            start.countDown();
        } finally {
            pool.shutdown();
        }
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(capacity, placed.get());
        assertEquals(Collections.singletonMap("sky-1", capacity), slots.counts());
    }
}
