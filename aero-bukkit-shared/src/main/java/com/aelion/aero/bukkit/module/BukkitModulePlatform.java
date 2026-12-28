package com.aelion.aero.bukkit.module;

import com.aelion.aero.common.module.ModuleContextBase;
import com.aelion.aero.common.module.ModulePlatform;
import java.nio.file.Path;
import java.util.logging.Level;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Connects the module loader to Bukkit, Spigot and Paper. */
public class BukkitModulePlatform implements ModulePlatform {

    private final JavaPlugin aero;

    public BukkitModulePlatform(JavaPlugin aero) {
        this.aero = aero;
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

    private Plugin find(String name) {
        for (Plugin plugin : aero.getServer().getPluginManager().getPlugins()) {
            if (plugin.getName().equalsIgnoreCase(name)) {
                return plugin;
            }
        }
        return null;
    }

    @Override
    public Path pluginDataFolder(String name) {
        return aero.getDataFolder().toPath().resolveSibling(name);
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
