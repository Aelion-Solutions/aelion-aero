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
        final String server;
        final long expiresAtMs;

        Slot(String server, long expiresAtMs) {
            this.server = server;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final LongSupplier clockMs;
    private final long ttlMs;
    private final Object lock = new Object();
    private final Map<UUID, Slot> byPlayer = new HashMap<UUID, Slot>();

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
                byPlayer.put(player, new Slot(server, expiresAtMs));
            }
            return picked;
        }
    }

    /** Hold a slot on a server that is already decided, replacing any slot the player held before. */
    public void reserve(UUID player, final String server) {
        if (player == null) {
            return;
        }
        reserve(Collections.singleton(player), counts -> server);
    }

    /** Free the player's slot, whichever server it is on. */
    public void release(UUID player) {
        if (player == null) {
            return;
        }
        synchronized (lock) {
            byPlayer.remove(player);
        }
    }

    /**
     * Free the player's slot only if it is on {@code server}, so a late result of an earlier
     * transfer does not drop the slot of a newer one.
     */
    public void release(UUID player, String server) {
        if (player == null) {
            return;
        }
        synchronized (lock) {
            Slot slot = byPlayer.get(player);
            if (slot != null && slot.server.equals(sanitize(server))) {
                byPlayer.remove(player);
            }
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
        Iterator<Map.Entry<UUID, Slot>> it = byPlayer.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Slot> entry = it.next();
            if (now >= entry.getValue().expiresAtMs) {
                it.remove();
            } else if (!ignored.contains(entry.getKey())) {
                counts.merge(entry.getValue().server, 1, Integer::sum);
            }
        }
        return counts;
    }

    private static String sanitize(String name) {
        if (Strings.isBlank(name)) {
            return "";
        }
        return name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "");
    }
}
