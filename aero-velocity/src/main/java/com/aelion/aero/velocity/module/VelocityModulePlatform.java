package com.aelion.aero.velocity.module;

import com.aelion.aero.common.control.SlotReservations;
import com.aelion.aero.common.module.ModuleContextBase;
import com.aelion.aero.common.module.ModulePlatform;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.proxy.ProxyServer;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.slf4j.Logger;

/** Connects the module loader to Velocity. */
public final class VelocityModulePlatform implements ModulePlatform {

    private final Object aero;
    private final ProxyServer proxy;
    private final Logger logger;
    private final SlotReservations reservations;
    private final Supplier<String> serverId;

    public VelocityModulePlatform(
            Object aero,
            ProxyServer proxy,
            Logger logger,
            SlotReservations reservations,
            Supplier<String> serverId
    ) {
        this.aero = aero;
        this.proxy = proxy;
        this.logger = logger;
        this.reservations = reservations;
        this.serverId = serverId;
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
        return find(name) != null;
    }

    private PluginContainer find(String name) {
        for (PluginContainer plugin : proxy.getPluginManager().getPlugins()) {
            if (name.equalsIgnoreCase(plugin.getDescription().getId())
                    || name.equalsIgnoreCase(plugin.getDescription().getName().orElse(""))) {
                return plugin;
            }
        }
        return null;
    }

    /** Velocity has no disabled plugins. */
    @Override
    public boolean isPluginEnabled(String name) {
        return isPluginInstalled(name);
    }

    @Override
    public ClassLoader pluginClassLoader(String name) {
        PluginContainer plugin = find(name);
        return plugin == null
                ? null
                : plugin.getInstance().map(instance -> instance.getClass().getClassLoader()).orElse(null);
    }

    @Override
    public String serverId() {
        return serverId.get();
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
