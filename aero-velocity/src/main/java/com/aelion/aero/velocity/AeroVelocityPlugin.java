package com.aelion.aero.velocity;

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
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.IOException;
import java.nio.file.Path;
import org.slf4j.Logger;

/**
 * Velocity entry point for Aelion Aero.
 */
@Plugin(
        id = "aelionaero",
        name = AeroConstants.NAME,
        version = AeroVersion.VERSION,
        authors = {"Aelion Solutions"},
        description = "Connects this Velocity proxy to Aelion Cloud",
        url = "https://github.com/Aelion-Solutions/aelion-aero"
)
public final class AeroVelocityPlugin {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private final Object httpLock = new Object();

    private volatile AeroConfig aeroConfig = AeroConfig.empty();
    private volatile PanelHttp panelHttp;
    private volatile boolean closed;
    private volatile AeroIo aeroIo;
    private volatile LocalServerState localState;
    private volatile VelocityFleetService fleetService;
    private BackendRegistryService registryService;
    private ControlHttpServer controlHttpServer;
    private FleetNotifyService notifyService;
    private VelocityFleetNotifyBridge notifyBridge;

    @Inject
    public AeroVelocityPlugin(
            ProxyServer proxy,
            Logger logger,
            @DataDirectory Path dataDirectory
    ) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialization(ProxyInitializeEvent event) {
        closed = false;
        localState = new LocalServerState();
        aeroIo = new AeroIo((msg, err) -> logger.warn("{}", msg, err));
        registryService = new BackendRegistryService(proxy, logger);
        fleetService = new VelocityFleetService(
                proxy, logger, this::aeroConfig, () -> panelHttp, () -> registryService, localState, aeroIo);
        notifyService = new FleetNotifyService(this::aeroConfig, this::deliverNotify);
        notifyBridge = new VelocityFleetNotifyBridge(this, proxy, notifyService);
        notifyBridge.start();
        controlHttpServer = new ControlHttpServer(logger, proxy, this, registryService);
        try {
            reloadAeroConfig();
        } catch (Exception e) {
            logger.error("Failed to load Aero config", e);
        }
        fleetService.start();
        proxy.getEventManager().register(this, new BackendPlayerRouter(registryService, logger));
        AeroVelocityCommand.register(this);
        logger.info("{} enabled on {}", AeroConstants.NAME, proxy.getVersion().getName());
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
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
        logger.info("{} disabled", AeroConstants.NAME);
    }

    ProxyServer proxy() {
        return proxy;
    }

    public AeroConfig aeroConfig() {
        return aeroConfig;
    }

    public AeroFleetService fleetService() {
        return fleetService;
    }

    VelocityFleetService velocityFleetService() {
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
                dataDirectory,
                getClass().getClassLoader(),
                msg -> logger.info(msg));
        aeroConfig = loaded;
        getOrCreatePanelHttp(loaded);
        if (controlHttpServer != null) {
            try {
                controlHttpServer.start(loaded.control());
            } catch (IOException e) {
                logger.error("Control API failed to start: {}", e.getMessage());
                throw e;
            }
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
