package com.aelion.aero.bungee;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.ProxyConfig;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.ReconnectHandler;
import net.md_5.bungee.api.Title;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.config.ConfigurationAdapter;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.plugin.PluginManager;
import net.md_5.bungee.api.scheduler.TaskScheduler;

/** A proxy that does nothing. Tests override what they need. */
public class StubProxyServer extends ProxyServer {

    private final Map<String, ServerInfo> servers;
    private final List<ProxiedPlayer> players;

    public StubProxyServer(Map<String, ServerInfo> servers, List<ProxiedPlayer> players) {
        this.servers = servers;
        this.players = players;
    }

    @Override
    public Map<String, ServerInfo> getServers() {
        return servers;
    }

    @Override
    public Map<String, ServerInfo> getServersCopy() {
        return new HashMap<>(servers);
    }

    @Override
    public ServerInfo getServerInfo(String name) {
        return servers.get(name);
    }

    @Override
    public ServerInfo constructServerInfo(
            String name, InetSocketAddress address, String motd, boolean restricted) {
        return null;
    }

    @Override
    public ServerInfo constructServerInfo(
            String name, SocketAddress address, String motd, boolean restricted) {
        return null;
    }

    @Override
    public Collection<ProxiedPlayer> getPlayers() {
        return players;
    }

    @Override
    public String getName() {
        return "test";
    }

    @Override
    public String getVersion() {
        return "1.0";
    }

    @Override
    public String getTranslation(String name, Object... args) {
        return name;
    }

    @Override
    public Logger getLogger() {
        return Logger.getLogger("test");
    }

    @Override
    public PluginManager getPluginManager() {
        return null;
    }

    @Override
    public ConfigurationAdapter getConfigurationAdapter() {
        return null;
    }

    @Override
    public void setConfigurationAdapter(ConfigurationAdapter adapter) {
    }

    @Override
    public ReconnectHandler getReconnectHandler() {
        return null;
    }

    @Override
    public void setReconnectHandler(ReconnectHandler handler) {
    }

    @Override
    public void stop() {
    }

    @Override
    public void stop(String reason) {
    }

    @Override
    public void registerChannel(String channel) {
    }

    @Override
    public void unregisterChannel(String channel) {
    }

    @Override
    public Collection<String> getChannels() {
        return Collections.emptyList();
    }

    @Override
    public String getGameVersion() {
        return "1.21";
    }

    @Override
    public int getProtocolVersion() {
        return 767;
    }

    @Override
    public CommandSender getConsole() {
        return null;
    }

    @Override
    public File getPluginsFolder() {
        return null;
    }

    @Override
    public TaskScheduler getScheduler() {
        return null;
    }

    @Override
    public int getOnlineCount() {
        return players.size();
    }

    @Override
    public void broadcast(String message) {
    }

    @Override
    public void broadcast(BaseComponent... message) {
    }

    @Override
    public void broadcast(BaseComponent message) {
    }

    @Override
    public Collection<String> getDisabledCommands() {
        return Collections.emptyList();
    }

    @Override
    public ProxyConfig getConfig() {
        return null;
    }

    @Override
    public Collection<ProxiedPlayer> matchPlayer(String match) {
        return Collections.emptyList();
    }

    @Override
    public ProxiedPlayer getPlayer(String name) {
        return null;
    }

    @Override
    public ProxiedPlayer getPlayer(UUID uuid) {
        return null;
    }

    @Override
    public Title createTitle() {
        return null;
    }

    @Override
    public Unsafe unsafe() {
        return null;
    }
}
