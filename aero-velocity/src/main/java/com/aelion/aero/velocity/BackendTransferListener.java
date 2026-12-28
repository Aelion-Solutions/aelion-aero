package com.aelion.aero.velocity;

import com.aelion.aero.common.control.BackendTransferHandler;
import com.aelion.aero.common.control.BackendTransferMessage;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;

/**
 * Receives transfer requests of backends and keeps clients off that channel.
 */
final class BackendTransferListener {

    static final MinecraftChannelIdentifier CHANNEL =
            MinecraftChannelIdentifier.from(BackendTransferMessage.CHANNEL);

    private final BackendTransferHandler handler;

    BackendTransferListener(BackendTransferHandler handler) {
        this.handler = handler;
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        if (!CHANNEL.equals(event.getIdentifier())) {
            return;
        }
        // Never forwarded, in either direction.
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        if (event.getSource() instanceof ServerConnection connection) {
            RegisteredServer server = connection.getServer();
            handler.handle(event.getData(), server.getServerInfo().getName(),
                    reply -> server.sendPluginMessage(CHANNEL, reply));
        }
    }
}
