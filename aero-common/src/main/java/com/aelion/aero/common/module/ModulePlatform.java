package com.aelion.aero.common.module;

/** What the module loader needs from Bukkit, Velocity or BungeeCord. */
public interface ModulePlatform extends ModuleScope.Log {

    /** Key of this platform under {@code main} in {@code aero-module.json}. */
    String key();

    /** Class loader of the server itself, without Aero or other plugins. */
    ClassLoader serverClassLoader();

    /** Whether a plugin with this name is installed, even if it is not enabled yet. */
    boolean isPluginInstalled(String name);

    /** Whether a plugin with this name is installed and enabled. */
    boolean isPluginEnabled(String name);

    /** Class loader of a plugin, or {@code null} if the plugin is not installed. */
    ClassLoader pluginClassLoader(String name);

    /** Id of this server in the panel, empty if Aero is not connected to one. */
    String serverId();

    /** Create the context a module gets. */
    ModuleContextBase createContext(ModuleContextBase.Parts parts);
}
