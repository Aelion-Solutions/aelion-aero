package com.aelion.aero.bukkit;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.common.Permissions;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.command.AeroCommandMessages;
import com.aelion.aero.common.command.AeroCommandService;
import com.aelion.aero.common.command.AeroStatusSnapshot;
import com.aelion.aero.common.command.DrainCommandArgs;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.module.ModuleReport;
import com.aelion.aero.common.util.Strings;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Classic Bukkit {@link CommandExecutor} / {@link TabCompleter} for {@code /aes}.
 */
public final class BukkitAeroCommandExecutor implements CommandExecutor, TabCompleter {

    private final JavaPlugin plugin;
    private final AeroConfigSupplier configSupplier;
    private final AeroReloadAction reloadAction;
    private final AeroFleetService fleetService;
    private final Supplier<PanelClient> panelClientSupplier;
    private final BukkitAeroBootstrap bootstrap;

    public BukkitAeroCommandExecutor(JavaPlugin plugin, BukkitAeroBootstrap bootstrap) {
        this.plugin = plugin;
        this.bootstrap = bootstrap;
        this.configSupplier = bootstrap::config;
        this.reloadAction = bootstrap::reloadAeroConfig;
        this.fleetService = bootstrap.fleetService();
        this.panelClientSupplier = bootstrap::panelClient;
    }

    public BukkitAeroCommandExecutor(
            JavaPlugin plugin,
            AeroConfigSupplier configSupplier,
            AeroReloadAction reloadAction,
            AeroFleetService fleetService
    ) {
        this(plugin, configSupplier, reloadAction, fleetService, null);
    }

    public BukkitAeroCommandExecutor(
            JavaPlugin plugin,
            AeroConfigSupplier configSupplier,
            AeroReloadAction reloadAction,
            AeroFleetService fleetService,
            Supplier<PanelClient> panelClientSupplier
    ) {
        this.plugin = plugin;
        this.bootstrap = null;
        this.configSupplier = configSupplier;
        this.reloadAction = reloadAction;
        this.fleetService = fleetService;
        this.panelClientSupplier = panelClientSupplier;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        BukkitPlatform platform = new BukkitPlatform(sender);
        if (!Permissions.allowsAny(platform::hasPermission)) {
            platform.send(AeroCommandMessages.noPermission());
            return true;
        }
        AeroCommandService.execute(args == null ? new String[0] : args, platform);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args == null) {
            return Collections.emptyList();
        }
        BukkitPlatform platform = new BukkitPlatform(sender);
        if (!Permissions.allowsAny(platform::hasPermission)) {
            return Collections.emptyList();
        }
        return AeroCommandService.tabComplete(args, platform, onlineNames());
    }

    /**
     * Registers the backend command name against plugin.yml.
     */
    public static void register(JavaPlugin plugin, BukkitAeroCommandExecutor executor, String name) {
        if (plugin.getCommand(name) != null) {
            plugin.getCommand(name).setExecutor(executor);
            plugin.getCommand(name).setTabCompleter(executor);
        }
    }

    private static List<String> onlineNames() {
        return Bukkit.getOnlinePlayers().stream()
                .map(Player::getName)
                .collect(Collectors.toList());
    }

    private final class BukkitPlatform implements AeroCommandService.Platform {
        private final CommandSender sender;

        private BukkitPlatform(CommandSender sender) {
            this.sender = sender;
        }

        @Override
        public void send(String legacyLine) {
            // AeroCommandStyle already emits section-sign (§) codes.
            sender.sendMessage(legacyLine == null ? "" : legacyLine);
        }

        @Override
        public void sendAll(List<String> legacyLines) {
            if (legacyLines == null) {
                return;
            }
            for (String line : legacyLines) {
                send(line);
            }
        }

        @Override
        public boolean hasPermission(String permission) {
            return sender.hasPermission(permission);
        }

        @Override
        public void runAsync(Runnable task) {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task);
        }

        @Override
        public void runSync(Runnable task) {
            plugin.getServer().getScheduler().runTask(plugin, task);
        }

        @Override
        public AeroConfig config() {
            return configSupplier.get();
        }

        @Override
        public void reloadConfig() throws Exception {
            reloadAction.run();
        }

        @Override
        public PanelClient panelClient() {
            if (panelClientSupplier != null) {
                PanelClient client = panelClientSupplier.get();
                if (client != null) {
                    return client;
                }
            }
            return AeroCommandService.Platform.super.panelClient();
        }

        @Override
        public boolean kickPlayer(String playerName, String message) {
            if (fleetService == null || Strings.isBlank(playerName)) {
                return false;
            }
            Player player = Bukkit.getPlayerExact(playerName.trim());
            if (player == null || !player.isOnline()) {
                return false;
            }
            return fleetService.kickPlayer(player.getUniqueId(), message);
        }

        @Override
        public boolean transferPlayer(String playerName, String serverKey, String groupKey) {
            if (fleetService == null || Strings.isBlank(playerName)) {
                return false;
            }
            final String trimmedName = playerName.trim();
            if (Bukkit.isPrimaryThread()) {
                return transferOnPrimaryThread(trimmedName, serverKey, groupKey);
            }
            if (!plugin.isEnabled()) {
                return false;
            }
            try {
                return Boolean.TRUE.equals(
                        plugin.getServer().getScheduler()
                                .callSyncMethod(plugin, () -> transferOnPrimaryThread(trimmedName, serverKey, groupKey))
                                .get(5L, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (Exception e) {
                return false;
            }
        }

        private boolean transferOnPrimaryThread(String playerName, String serverKey, String groupKey) {
            Player player = Bukkit.getPlayerExact(playerName);
            if (player == null || !player.isOnline()) {
                return false;
            }
            if (Strings.isNotBlank(serverKey)) {
                return fleetService.transferToServer(player.getUniqueId(), serverKey);
            }
            if (Strings.isNotBlank(groupKey)) {
                return fleetService.transferToGroup(player.getUniqueId(), groupKey);
            }
            return false;
        }

        @Override
        public List<String> onlinePlayerNames() {
            return onlineNames();
        }

        @Override
        public ModuleReport modules() {
            return bootstrap == null ? ModuleReport.off() : bootstrap.moduleReport();
        }

        @Override
        public AeroCommandService.ActionResult reloadModule(String id) {
            return bootstrap == null
                    ? AeroCommandService.Platform.super.reloadModule(id)
                    : bootstrap.reloadModule(id);
        }

        @Override
        public AeroStatusSnapshot statusSnapshot() {
            if (bootstrap != null) {
                return bootstrap.statusSnapshot();
            }
            return AeroCommandService.Platform.super.statusSnapshot();
        }

        @Override
        public List<String> liveServerNames() {
            if (bootstrap != null) {
                return bootstrap.liveServerNames();
            }
            return AeroCommandService.Platform.super.liveServerNames();
        }

        @Override
        public List<String> liveGroupNames() {
            if (bootstrap != null) {
                return bootstrap.liveGroupNames();
            }
            return AeroCommandService.Platform.super.liveGroupNames();
        }

        @Override
        public AeroCommandService.ActionResult sendPlayers(String sourceSelector, String targetSelector) {
            if (bootstrap != null) {
                return bootstrap.sendPlayers(sourceSelector, targetSelector);
            }
            return AeroCommandService.Platform.super.sendPlayers(sourceSelector, targetSelector);
        }

        @Override
        public AeroCommandService.ActionResult drainTarget(DrainCommandArgs.DrainRequest request) {
            if (bootstrap != null) {
                return bootstrap.drainTarget(request);
            }
            return AeroCommandService.Platform.super.drainTarget(request);
        }

        @Override
        public AeroCommandService.ActionResult setMaintenance(DrainCommandArgs.MaintenanceRequest request) {
            if (bootstrap != null) {
                return bootstrap.setMaintenance(request);
            }
            return AeroCommandService.Platform.super.setMaintenance(request);
        }

        @Override
        public AeroCommandService.ActionResult broadcast(ControlBroadcastRequest request) {
            if (bootstrap != null) {
                return bootstrap.broadcast(request);
            }
            return AeroCommandService.Platform.super.broadcast(request);
        }
    }

    @FunctionalInterface
    public interface AeroConfigSupplier {
        AeroConfig get();
    }

    /**
     * Reload action that may throw checked exceptions (e.g. when the loopback
     * control API fails to bind on the requested port); the throwing signature
     * is required so {@code /aes reload} surfaces failures to the sender
     * instead of silently swallowing them.
     */
    @FunctionalInterface
    public interface AeroReloadAction {
        void run() throws Exception;
    }
}
