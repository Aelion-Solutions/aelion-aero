package com.aelion.aero.bukkit.module;

import com.aelion.aero.common.module.ModuleContextBase;
import com.aelion.aero.common.module.ModulePlatform;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Connects the module loader to Bukkit, Spigot and Paper. */
public class BukkitModulePlatform implements ModulePlatform {

    private final JavaPlugin aero;
    private final Supplier<String> serverId;

    public BukkitModulePlatform(JavaPlugin aero, Supplier<String> serverId) {
        this.aero = aero;
        this.serverId = serverId;
    }

    @Override
    public String key() {
        return "bukkit";
    }

    @Override
    public ClassLoader serverClassLoader() {
        return aero.getServer().getClass().getClassLoader();
    }

    @Override
    public boolean isPluginInstalled(String name) {
        return find(name) != null;
    }

    @Override
    public boolean isPluginEnabled(String name) {
        Plugin plugin = find(name);
        return plugin != null && plugin.isEnabled();
    }

    /** All plugins are loaded before Aero starts, but this one may not be enabled yet. */
    @Override
    public ClassLoader pluginClassLoader(String name) {
        Plugin plugin = find(name);
        return plugin == null ? null : plugin.getClass().getClassLoader();
    }

    @Override
    public String serverId() {
        return serverId.get();
    }

    private Plugin find(String name) {
        for (Plugin plugin : aero.getServer().getPluginManager().getPlugins()) {
            if (plugin.getName().equalsIgnoreCase(name)) {
                return plugin;
            }
        }
        return null;
    }

    @Override
    public ModuleContextBase createContext(ModuleContextBase.Parts parts) {
        return new BukkitContext(aero, parts);
    }

    @Override
    public void write(Level level, String message, Throwable error) {
        aero.getLogger().log(level, message, error);
    }
}
