package com.aelion.aero.bungee;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.common.AeroConstants;
import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.AeroVersion;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelHttp;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.config.AeroConfigLoader;
import com.aelion.aero.common.fleet.FleetNotifyService;
import com.aelion.aero.common.fleet.LocalServerState;
import java.io.IOException;
import java.util.logging.Level;
import net.md_5.bungee.api.plugin.Plugin;

/**
 * BungeeCord / Waterfall entry point for Aelion Aero.
 */
public final class AeroBungeePlugin extends Plugin {

    private final Object httpLock = new Object();

    private volatile AeroConfig aeroConfig = AeroConfig.empty();
    private volatile PanelHttp panelHttp;
    private volatile boolean closed;
    private volatile AeroIo aeroIo;
    private volatile LocalServerState localState;
    private volatile BungeeFleetService fleetService;
    private BackendRegistryService registryService;
    private ControlHttpServer controlHttpServer;
    private FleetNotifyService notifyService;
    private BungeeFleetNotifyBridge notifyBridge;

    @Override
    public void onEnable() {
        closed = false;
        localState = new LocalServerState();
        aeroIo = new AeroIo((msg, err) -> getLogger().log(Level.WARNING, msg, err));
        registryService = new BackendRegistryService(getProxy(), getLogger());
        fleetService = new BungeeFleetService(
                getProxy(), getLogger(), this::aeroConfig, () -> panelHttp, () -> registryService, localState, aeroIo);
        notifyService = new FleetNotifyService(this::aeroConfig, this::deliverNotify);
        notifyBridge = new BungeeFleetNotifyBridge(this, notifyService);
        notifyBridge.start();
        controlHttpServer = new ControlHttpServer(getLogger(), getProxy(), this, registryService);
        try {
            reloadAeroConfig();
        } catch (Exception e) {
            getLogger().severe("Failed to load Aero config: " + e.getMessage());
        }
        fleetService.start();
        getProxy().getPluginManager().registerListener(this, new BackendPlayerRouter(registryService, getLogger()));
        getProxy().getPluginManager().registerCommand(this, new AeroBungeeCommand(this));
        getLogger().info(AeroConstants.NAME + " " + AeroVersion.VERSION + " enabled on BungeeCord/Waterfall");
    }

    @Override
    public void onDisable() {
        closed = true;
        if (fleetService != null) {
            fleetService.stop();
            fleetService = null;
        }
        if (aeroIo != null) {
            aeroIo.close();
            aeroIo = null;
        }
        if (notifyBridge != null) {
            notifyBridge.stop();
            notifyBridge = null;
        }
        notifyService = null;
        if (controlHttpServer != null) {
            controlHttpServer.stop();
        }
        synchronized (httpLock) {
            if (panelHttp != null) {
                panelHttp.close();
                panelHttp = null;
            }
        }
        getLogger().info(AeroConstants.NAME + " disabled");
    }

    public AeroConfig aeroConfig() {
        return aeroConfig;
    }

    public AeroFleetService fleetService() {
        return fleetService;
    }

    BungeeFleetService bungeeFleetService() {
        return fleetService;
    }

    LocalServerState localState() {
        return localState;
    }

    PanelHttp currentPanelHttp() {
        return panelHttp;
    }

    ControlHttpServer controlHttpServer() {
        return controlHttpServer;
    }

    public PanelClient panelClient() {
        AeroConfig cfg = aeroConfig;
        PanelHttp http = getOrCreatePanelHttp(cfg);
        return http == null ? null : http.panelClient(cfg);
    }

    BackendRegistryService registryService() {
        return registryService;
    }

    FleetNotifyService notifyService() {
        return notifyService;
    }

    private void deliverNotify(java.util.UUID playerId, String legacyLine) {
        if (notifyBridge != null) {
            notifyBridge.deliver(playerId, legacyLine);
        }
    }

    public void reloadAeroConfig() throws IOException {
        AeroConfig loaded = AeroConfigLoader.loadDataDirectory(
                getDataFolder().toPath(),
                getClass().getClassLoader(),
                msg -> getLogger().info(msg));
        aeroConfig = loaded;
        getOrCreatePanelHttp(loaded);
        if (controlHttpServer != null) {
            controlHttpServer.start(loaded.control());
        }
    }

    private PanelHttp getOrCreatePanelHttp(AeroConfig cfg) {
        if (closed) {
            return null;
        }
        boolean insecure = cfg != null && cfg.panelInsecureSsl();
        PanelHttp current = panelHttp;
        if (current != null && current.insecureSsl() == insecure) {
            return current;
        }
        PanelHttp previous = null;
        PanelHttp next;
        synchronized (httpLock) {
            if (closed) {
                return null;
            }
            current = panelHttp;
            if (current != null && current.insecureSsl() == insecure) {
                return current;
            }
            previous = current;
            next = new PanelHttp(insecure);
            panelHttp = next;
        }
        if (previous != null) {
            previous.closeGracefully();
        }
        return next;
    }
}
