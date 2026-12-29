package com.aelion.aero.bungee.module;

import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.module.ModuleContextBase;
import com.aelion.aero.common.module.ModulePlatform;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.md_5.bungee.api.plugin.Plugin;

/** Connects the module loader to BungeeCord and Waterfall. */
public final class BungeeModulePlatform implements ModulePlatform {

    private final Plugin aero;
    private final SlotReservations reservations;
    private final Supplier<String> serverId;

    public BungeeModulePlatform(Plugin aero, SlotReservations reservations, Supplier<String> serverId) {
        this.aero = aero;
        this.reservations = reservations;
        this.serverId = serverId;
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
        return find(name) != null;
    }

    private Plugin find(String name) {
        for (Plugin plugin : aero.getProxy().getPluginManager().getPlugins()) {
            if (name.equalsIgnoreCase(plugin.getDescription().getName())) {
                return plugin;
            }
        }
        return null;
    }

    /** BungeeCord has no disabled plugins. */
    @Override
    public boolean isPluginEnabled(String name) {
        return isPluginInstalled(name);
    }

    /** BungeeCord loads all plugins before Aero starts, but this one may not be enabled yet. */
    @Override
    public ClassLoader pluginClassLoader(String name) {
        Plugin plugin = find(name);
        return plugin == null ? null : plugin.getClass().getClassLoader();
    }

    @Override
    public String serverId() {
        return serverId.get();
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
