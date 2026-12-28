package com.aelion.aero.module;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/** Context shared by all proxies. A module that only needs this runs on every proxy type. */
public interface ProxyModuleContext extends ModuleContext {

    /**
     * @param player player id
     * @return name of the server the player is on
     */
    Optional<String> serverOf(UUID player);

    /**
     * Called before a player moves from one server to another, not for the first server after login.
     * The switch waits for the handler, so it must not block.
     *
     * @param handler handler that may cancel the switch
     */
    void onServerSwitch(Consumer<ServerSwitch> handler);

    /**
     * Called after a player left the proxy.
     *
     * @param handler gets the player's id
     */
    void onDisconnect(Consumer<UUID> handler);
}
