package com.aelion.aero.module.bungee;

import com.aelion.aero.module.ProxyModuleContext;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.plugin.Listener;

/** Context of a module on BungeeCord and Waterfall ({@code main.bungee}). */
public interface BungeeModuleContext extends ProxyModuleContext {

    /** @return the proxy */
    ProxyServer proxy();

    /**
     * @param listener listener with {@code @EventHandler} methods; its class must be public, or BungeeCord
     *                 cannot call them
     */
    void registerListener(Listener listener);
}
