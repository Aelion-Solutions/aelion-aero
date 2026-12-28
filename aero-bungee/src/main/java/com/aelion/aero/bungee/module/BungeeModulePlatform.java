package com.aelion.aero.bungee.module;

import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.module.ModuleContextBase;
import com.aelion.aero.common.module.ModulePlatform;
import java.nio.file.Path;
import java.util.logging.Level;
import net.md_5.bungee.api.plugin.Plugin;

/** Connects the module loader to BungeeCord and Waterfall. */
public final class BungeeModulePlatform implements ModulePlatform {

    private final Plugin aero;
    private final SlotReservations reservations;

    public BungeeModulePlatform(Plugin aero, SlotReservations reservations) {
        this.aero = aero;
        this.reservations = reservations;
    }

    @Override
    public String key() {
        return "bungee";
    }

    @Override
    public ClassLoader serverClassLoader() {
        return aero.getProxy().getClass().getClassLoader();
    }

    @Override
    public boolean isPluginInstalled(String name) {
        for (Plugin plugin : aero.getProxy().getPluginManager().getPlugins()) {
            if (name.equalsIgnoreCase(plugin.getDescription().getName())) {
                return true;
            }
        }
        return false;
    }

    /** BungeeCord has no disabled plugins. */
    @Override
    public boolean isPluginEnabled(String name) {
        return isPluginInstalled(name);
    }

    @Override
    public Path pluginDataFolder(String name) {
        return aero.getDataFolder().toPath().resolveSibling(name);
    }

    @Override
    public ModuleContextBase createContext(ModuleContextBase.Parts parts) {
        return new BungeeContext(aero, reservations, parts);
    }

    @Override
    public void write(Level level, String message, Throwable error) {
        aero.getLogger().log(level, message, error);
    }
}
