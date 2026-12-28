package com.aelion.aero.common.control;

import com.aelion.aero.common.util.Strings;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Slots held on backends for players Aero is currently moving. Shared by every transfer path of a
 * proxy so two transfers at the same moment cannot both count on the last free slot.
 *
 * <p>A slot is freed when its player arrives, fails to connect or disconnects. The TTL only covers
 * transfers whose outcome never gets reported.
 */
public final class SlotReservations {

    /** Longer than the default 5s backend connect timeout of Velocity and BungeeCord. */
    public static final long DEFAULT_TTL_MS = 15_000L;

    private static final class Slot {
        /** Connection attempts using this slot, so a rejected double click does not free it. */
        int attempts;
        long expiresAtMs;
    }

    private final LongSupplier clockMs;
    private final long ttlMs;
    private final Object lock = new Object();
    private final Map<UUID, Map<String, Slot>> byPlayer = new HashMap<UUID, Map<String, Slot>>();

    public SlotReservations() {
        this(System::currentTimeMillis, DEFAULT_TTL_MS);
    }

    public SlotReservations(LongSupplier clockMs, long ttlMs) {
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.ttlMs = Math.max(250L, ttlMs);
    }

    /**
     * Pick a server and hold one slot per player on it, as one step.
     *
     * @param players players that move together; slots they already hold are not counted
     * @param picker  gets the held slots per sanitized server name and returns a server name, or
     *                {@code null} when nothing fits. Runs under the ledger lock, so it must not block.
     * @return the picked server name, or {@code null}
     */
    public String reserve(Collection<UUID> players, Function<Map<String, Integer>, String> picker) {
        if (players == null || players.isEmpty() || picker == null) {
            return null;
        }
        Set<UUID> movers = new HashSet<UUID>(players);
        movers.remove(null);
        if (movers.isEmpty()) {
            return null;
        }
        synchronized (lock) {
            String picked = picker.apply(countsLocked(movers));
            String server = sanitize(picked);
            if (server.isEmpty()) {
                return null;
            }
            long expiresAtMs = clockMs.getAsLong() + ttlMs;
            for (UUID player : movers) {
                Slot slot = byPlayer
                        .computeIfAbsent(player, ignored -> new HashMap<String, Slot>())
                        .computeIfAbsent(server, ignored -> new Slot());
                slot.attempts++;
                slot.expiresAtMs = expiresAtMs;
            }
            return picked;
        }
    }

    /** Hold a slot on a server that is already decided. */
    public void reserve(UUID player, final String server) {
        if (player == null) {
            return;
        }
        reserve(Collections.singleton(player), counts -> server);
    }

    /** One attempt to connect the player to {@code server} failed; frees the slot after the last one. */
    public void failed(UUID player, String server) {
        synchronized (lock) {
            Map<String, Slot> slots = byPlayer.get(player);
            Slot slot = slots == null ? null : slots.get(sanitize(server));
            if (slot != null && --slot.attempts <= 0) {
                removeLocked(player, slots, server);
            }
        }
    }

    /** The player is on {@code server} and counted there, so the slot is no longer needed. */
    public void arrived(UUID player, String server) {
        synchronized (lock) {
            Map<String, Slot> slots = byPlayer.get(player);
            if (slots != null) {
                removeLocked(player, slots, server);
            }
        }
    }

    /** The player left the proxy; frees everything they held. */
    public void disconnected(UUID player) {
        synchronized (lock) {
            byPlayer.remove(player);
        }
    }

    /** Whether Aero is currently moving the player to {@code server}. */
    public boolean holds(UUID player, String server) {
        synchronized (lock) {
            Map<String, Slot> slots = byPlayer.get(player);
            Slot slot = slots == null ? null : slots.get(sanitize(server));
            return slot != null && clockMs.getAsLong() < slot.expiresAtMs;
        }
    }

    /** Held slots per sanitized server name. */
    public Map<String, Integer> counts() {
        synchronized (lock) {
            return countsLocked(Collections.<UUID>emptySet());
        }
    }

    public void clear() {
        synchronized (lock) {
            byPlayer.clear();
        }
    }

    private Map<String, Integer> countsLocked(Set<UUID> ignored) {
        long now = clockMs.getAsLong();
        Map<String, Integer> counts = new HashMap<String, Integer>();
        Iterator<Map.Entry<UUID, Map<String, Slot>>> players = byPlayer.entrySet().iterator();
        while (players.hasNext()) {
            Map.Entry<UUID, Map<String, Slot>> player = players.next();
            Iterator<Map.Entry<String, Slot>> slots = player.getValue().entrySet().iterator();
            while (slots.hasNext()) {
                Map.Entry<String, Slot> slot = slots.next();
                if (now >= slot.getValue().expiresAtMs) {
                    slots.remove();
                } else if (!ignored.contains(player.getKey())) {
                    counts.merge(slot.getKey(), 1, Integer::sum);
                }
            }
            if (player.getValue().isEmpty()) {
                players.remove();
            }
        }
        return counts;
    }

    private void removeLocked(UUID player, Map<String, Slot> slots, String server) {
        slots.remove(sanitize(server));
        if (slots.isEmpty()) {
            byPlayer.remove(player);
        }
    }

    private static String sanitize(String name) {
        if (Strings.isBlank(name)) {
            return "";
        }
        return name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "");
    }
}
