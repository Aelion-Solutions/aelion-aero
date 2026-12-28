package com.aelion.aero.module.bukkit;

import com.aelion.aero.module.ModuleContext;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

/** Context of a module on Bukkit, Spigot and Paper ({@code main.bukkit}). */
public interface BukkitModuleContext extends ModuleContext {

    /**
     * @param listener listener with {@code @EventHandler} methods
     */
    void registerListener(Listener listener);

    /**
     * Aero's own plugin object, for Bukkit methods that ask for a plugin. Aero does not know what is
     * registered with it directly, so the module has to remove that itself in {@code disable()}.
     *
     * @return Aero's plugin
     */
    Plugin plugin();
}
