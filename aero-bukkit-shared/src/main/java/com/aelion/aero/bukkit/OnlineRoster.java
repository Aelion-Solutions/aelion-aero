package com.aelion.aero.bukkit;

import com.aelion.aero.common.control.ControlPlayerEntry;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Join/quit roster with per-player telemetry ({@code pingMs}, {@code protocolVersion},
 * {@code connectedAtEpochMs}) updated on the primary thread and readable from any thread.
 * Entries are removed immediately on quit so memory never leaks.
 */
final class OnlineRoster implements Listener {

    private static final long REFRESH_PERIOD_TICKS = 40L;

    private static final class TrackedPlayer {
        final String name;
        final long connectedAtEpochMs;
        volatile long pingMs;
        volatile int protocolVersion;

        TrackedPlayer(String name, long connectedAtEpochMs, long pingMs, int protocolVersion) {
            this.name = name;
            this.connectedAtEpochMs = connectedAtEpochMs;
            this.pingMs = pingMs;
            this.protocolVersion = protocolVersion;
        }
    }

    private final ConcurrentHashMap<UUID, TrackedPlayer> players =
            new ConcurrentHashMap<UUID, TrackedPlayer>();
    private final AtomicInteger maxPlayers = new AtomicInteger();
    private final LongSupplier clockMs;
    private BukkitTask refreshTask;

    OnlineRoster(JavaPlugin plugin) {
        this.clockMs = System::currentTimeMillis;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        seed();
        this.refreshTask = Bukkit.getScheduler().runTaskTimer(
                plugin,
                this::refreshLiveTelemetryOnMainThread,
                REFRESH_PERIOD_TICKS,
                REFRESH_PERIOD_TICKS);
    }

    /**
     * Pure in-memory constructor for unit tests (no Bukkit server required).
     */
    OnlineRoster(LongSupplier clockMs, int initialMaxPlayers) {
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.maxPlayers.set(initialMaxPlayers);
    }

    private void seed() {
        long now = clockMs.getAsLong();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player != null) {
                players.put(
                        player.getUniqueId(),
                        new TrackedPlayer(
                                player.getName(),
                                now,
                                BukkitPlayerTelemetry.readPing(player),
                                BukkitPlayerTelemetry.readProtocolVersion(player)));
            }
        }
        maxPlayers.set(Bukkit.getMaxPlayers());
    }

    void stop() {
        if (refreshTask != null) {
            refreshTask.cancel();
            refreshTask = null;
        }
        players.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (player != null) {
            recordJoin(
                    player.getUniqueId(),
                    player.getName(),
                    BukkitPlayerTelemetry.readPing(player),
                    BukkitPlayerTelemetry.readProtocolVersion(player));
        }
        maxPlayers.set(Bukkit.getMaxPlayers());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (player != null) {
            recordQuit(player.getUniqueId());
        }
        maxPlayers.set(Bukkit.getMaxPlayers());
    }

    void recordJoin(UUID uuid, String name, long pingMs, int protocolVersion) {
        if (uuid == null) {
            return;
        }
        players.put(uuid, new TrackedPlayer(name, clockMs.getAsLong(), pingMs, protocolVersion));
    }

    void updateTelemetry(UUID uuid, long pingMs, int protocolVersion) {
        if (uuid == null) {
            return;
        }
        TrackedPlayer tracked = players.get(uuid);
        if (tracked != null) {
            tracked.pingMs = pingMs;
            tracked.protocolVersion = protocolVersion;
        }
    }

    void recordQuit(UUID uuid) {
        if (uuid != null) {
            players.remove(uuid);
        }
    }

    /**
     * Refresh ping/protocol for all online players on the primary thread and prune stale entries.
     */
    List<ControlPlayerEntry> refreshLiveTelemetryOnMainThread() {
        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        Set<UUID> alive = new HashSet<UUID>(online.size());
        long now = clockMs.getAsLong();
        for (Player player : online) {
            if (player == null) {
                continue;
            }
            UUID id = player.getUniqueId();
            alive.add(id);
            long ping = BukkitPlayerTelemetry.readPing(player);
            int proto = BukkitPlayerTelemetry.readProtocolVersion(player);
            TrackedPlayer existing = players.get(id);
            if (existing == null) {
                players.put(id, new TrackedPlayer(player.getName(), now, ping, proto));
            } else {
                existing.pingMs = ping;
                existing.protocolVersion = proto;
            }
        }
        if (players.size() > alive.size()) {
            players.keySet().retainAll(alive);
        }
        maxPlayers.set(Bukkit.getMaxPlayers());
        return snapshot();
    }

    int size() {
        return players.size();
    }

    int maxPlayers() {
        return maxPlayers.get();
    }

    List<ControlPlayerEntry> snapshot() {
        List<ControlPlayerEntry> out = new ArrayList<ControlPlayerEntry>(players.size());
        for (Map.Entry<UUID, TrackedPlayer> entry : players.entrySet()) {
            TrackedPlayer p = entry.getValue();
            out.add(new ControlPlayerEntry(
                    entry.getKey().toString(),
                    p.name,
                    p.pingMs,
                    p.protocolVersion,
                    p.connectedAtEpochMs));
        }
        return out;
    }
}
