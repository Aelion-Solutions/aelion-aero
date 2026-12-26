package com.aelion.aero.common.control;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Thread-safe tracker for per-player session connect timestamps ({@code connectedAtEpochMs}).
 * Entries are inserted on connect/join and removed immediately on disconnect to avoid leaks.
 */
public final class PlayerSessionTracker {

    private final ConcurrentHashMap<UUID, Long> connectedAtByPlayer = new ConcurrentHashMap<UUID, Long>();
    private final LongSupplier clockMs;

    public PlayerSessionTracker() {
        this(System::currentTimeMillis);
    }

    public PlayerSessionTracker(LongSupplier clockMs) {
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
    }

    /**
     * Record a fresh connect/join timestamp for {@code playerId}.
     */
    public long onConnect(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        long now = clockMs.getAsLong();
        connectedAtByPlayer.put(playerId, Long.valueOf(now));
        return now;
    }

    /**
     * Return existing connect timestamp, or record the current time if not yet tracked
     * (for example, players already online before a plugin reload).
     */
    public long ensureConnected(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        Long existing = connectedAtByPlayer.get(playerId);
        if (existing != null) {
            return existing.longValue();
        }
        long now = clockMs.getAsLong();
        Long raced = connectedAtByPlayer.putIfAbsent(playerId, Long.valueOf(now));
        return raced != null ? raced.longValue() : now;
    }

    /**
     * Remove {@code playerId} on disconnect.
     */
    public void onDisconnect(UUID playerId) {
        if (playerId != null) {
            connectedAtByPlayer.remove(playerId);
        }
    }

    /**
     * Return the tracked connect timestamp, or {@code 0L} if absent.
     */
    public long connectedAt(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        Long value = connectedAtByPlayer.get(playerId);
        return value == null ? 0L : value.longValue();
    }

    /**
     * Defensive leak guard: remove any tracked UUID not present in {@code currentlyOnline}.
     */
    public void pruneExcept(Collection<UUID> currentlyOnline) {
        if (connectedAtByPlayer.isEmpty()) {
            return;
        }
        if (currentlyOnline == null || currentlyOnline.isEmpty()) {
            connectedAtByPlayer.clear();
            return;
        }
        Set<UUID> alive = currentlyOnline instanceof Set
                ? (Set<UUID>) currentlyOnline
                : new HashSet<UUID>(currentlyOnline);
        connectedAtByPlayer.keySet().retainAll(alive);
    }

    public void clear() {
        connectedAtByPlayer.clear();
    }

    public int size() {
        return connectedAtByPlayer.size();
    }
}
