package com.aelion.aero.bungee;

import com.aelion.aero.common.control.BackendTransferHandler;
import com.aelion.aero.common.control.BackendTransferMessage;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.PluginMessageEvent;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.event.EventHandler;

/**
 * Receives transfer requests of backends and keeps clients off that channel.
 */
public final class BackendTransferListener implements Listener {

    private final BackendTransferHandler handler;

    BackendTransferListener(BackendTransferHandler handler) {
        this.handler = handler;
    }

    @EventHandler
    public void onPluginMessage(PluginMessageEvent event) {
        if (!BackendTransferMessage.CHANNEL.equals(event.getTag())) {
            return;
        }
        // Never forwarded, in either direction.
        event.setCancelled(true);
        if (event.getSender() instanceof Server) {
            ServerInfo server = ((Server) event.getSender()).getInfo();
            handler.handle(event.getData(), server.getName(), reply -> send(server, reply));
        }
    }

    /**
     * Not {@link ServerInfo#sendData}: right after a switch it may pick the player who just left and
     * send to their new server.
     */
    private static void send(ServerInfo server, byte[] message) {
        for (ProxiedPlayer player : server.getPlayers()) {
            Server connection = player.getServer();
            if (connection != null && connection.getInfo().getName().equals(server.getName())) {
                connection.sendData(BackendTransferMessage.CHANNEL, message);
                return;
            }
        }
    }
}
