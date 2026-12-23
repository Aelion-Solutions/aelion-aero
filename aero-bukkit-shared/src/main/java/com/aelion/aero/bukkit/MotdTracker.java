package com.aelion.aero.bukkit;

import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerListPingEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Tracks the live server-list MOTD (base {@code getMotd()} + {@link ServerListPingEvent} mutations).
 *
 * <p>Base {@code getMotd()} is sampled periodically on the main thread and only overwrites the
 * tracked MOTD when the base value itself changes, so plugins that mutate {@code ServerListPingEvent}
 * keep their ping override while plugins that update {@code Bukkit.getServer().motd(...)} directly
 * are picked up without requiring external pings.
 */
public final class MotdTracker implements Listener {

    private static final long REFRESH_INTERVAL_TICKS = 40L;

    private final AtomicReference<String> lastBaseMotd = new AtomicReference<String>("");
    private final AtomicReference<String> motd = new AtomicReference<String>("");
    private final BukkitTask refreshTask;

    public MotdTracker(JavaPlugin plugin) {
        seedFromServer();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        this.refreshTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin,
                new Runnable() {
                    @Override
                    public void run() {
                        refreshFromServer();
                    }
                },
                REFRESH_INTERVAL_TICKS,
                REFRESH_INTERVAL_TICKS
        );
    }

    public String motd() {
        String current = motd.get();
        return current == null ? "" : current;
    }

    public void stop() {
        if (refreshTask != null) {
            refreshTask.cancel();
        }
    }

    void refreshFromServer() {
        String base = readServerMotd();
        if (base == null) {
            return;
        }
        String previousBase = lastBaseMotd.getAndSet(base);
        if (!base.equals(previousBase)) {
            motd.set(base);
        }
    }

    private void seedFromServer() {
        String base = readServerMotd();
        if (base != null) {
            lastBaseMotd.set(base);
            motd.set(base);
        }
    }

    private static String readServerMotd() {
        try {
            return Bukkit.getServer().getMotd();
        } catch (RuntimeException ignored) {
            // Some legacy forks may not expose getMotd safely
            return null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPing(ServerListPingEvent event) {
        String pingMotd = event.getMotd();
        if (pingMotd != null) {
            motd.set(pingMotd);
        }
    }
}
