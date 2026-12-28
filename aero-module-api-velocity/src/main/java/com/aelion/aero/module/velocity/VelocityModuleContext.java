package com.aelion.aero.module.velocity;

import com.aelion.aero.module.ProxyModuleContext;
import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.proxy.ProxyServer;

/** Context of a module on Velocity ({@code main.velocity}). */
public interface VelocityModuleContext extends ProxyModuleContext {

    /** @return the proxy */
    ProxyServer proxy();

    /**
     * @param listener listener with {@code @Subscribe} methods
     */
    void registerListener(Object listener);

    /**
     * Listen to one event.
     *
     * @param event    event class
     * @param priority handlers with a higher number run first; 0 is normal
     * @param handler  handler
     * @param <E>      event type
     */
    <E> void subscribe(Class<E> event, short priority, EventHandler<E> handler);
}
