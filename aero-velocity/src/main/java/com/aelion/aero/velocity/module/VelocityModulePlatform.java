package com.aelion.aero.velocity.module;

import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.module.ModuleContextBase;
import com.aelion.aero.common.module.ModulePlatform;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.proxy.ProxyServer;
import java.nio.file.Path;
import java.util.logging.Level;
import org.slf4j.Logger;

/** Connects the module loader to Velocity. */
public final class VelocityModulePlatform implements ModulePlatform {

    private final Object aero;
    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataFolder;
    private final SlotReservations reservations;

    public VelocityModulePlatform(
            Object aero,
            ProxyServer proxy,
            Logger logger,
            Path dataFolder,
            SlotReservations reservations
    ) {
        this.aero = aero;
        this.proxy = proxy;
        this.logger = logger;
        this.dataFolder = dataFolder;
        this.reservations = reservations;
    }

    @Override
    public String key() {
        return "velocity";
    }

    @Override
    public ClassLoader serverClassLoader() {
        return proxy.getClass().getClassLoader();
    }

    @Override
    public boolean isPluginInstalled(String name) {
        for (PluginContainer plugin : proxy.getPluginManager().getPlugins()) {
            if (name.equalsIgnoreCase(plugin.getDescription().getId())
                    || name.equalsIgnoreCase(plugin.getDescription().getName().orElse(""))) {
                return true;
            }
        }
        return false;
    }

    /** Velocity has no disabled plugins. */
    @Override
    public boolean isPluginEnabled(String name) {
        return isPluginInstalled(name);
    }

    @Override
    public Path pluginDataFolder(String name) {
        return dataFolder.resolveSibling(name);
    }

    @Override
    public ModuleContextBase createContext(ModuleContextBase.Parts parts) {
        return new VelocityContext(aero, proxy, reservations, parts);
    }

    @Override
    public void write(Level level, String message, Throwable error) {
        if (level.intValue() >= Level.SEVERE.intValue()) {
            logger.error(message, error);
        } else if (level.intValue() >= Level.WARNING.intValue()) {
            logger.warn(message, error);
        } else {
            logger.info(message, error);
        }
    }
}
