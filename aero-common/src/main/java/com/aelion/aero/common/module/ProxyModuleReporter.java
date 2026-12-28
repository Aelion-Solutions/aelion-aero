package com.aelion.aero.common.module;

import com.aelion.aero.common.AeroIo;
import com.aelion.aero.common.api.PanelApiException;
import com.aelion.aero.common.api.PanelClient;
import com.aelion.aero.common.api.PanelNotConfiguredException;
import com.aelion.aero.common.api.SelfStatusRequest;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Tells the panel which modules a proxy runs. Backends send this with their regular status, but
 * proxies have none. A proxy without a module list sends nothing.
 */
public final class ProxyModuleReporter {

    /** The panel forgets a status after 60 seconds, so one push may fail without a gap. */
    static final long PERIOD_MS = 25_000L;

    private final Supplier<ModuleReport> report;
    private final Supplier<PanelClient> client;
    private ScheduledFuture<?> task;

    public ProxyModuleReporter(Supplier<ModuleReport> report, Supplier<PanelClient> client) {
        this.report = report;
        this.client = client;
    }

    /** Call this once the modules have been started. */
    public synchronized void start(AeroIo io) {
        if (report.get().active()) {
            task = io.scheduleWithFixedDelay(this::push, 0L, PERIOD_MS, TimeUnit.MILLISECONDS);
        }
    }

    public synchronized void stop() {
        if (task != null) {
            task.cancel(false);
            task = null;
        }
    }

    void push() {
        PanelClient panel = client.get();
        if (panel == null) {
            return;
        }
        SelfStatusRequest request = new SelfStatusRequest();
        request.setModuleReport(report.get());
        try {
            panel.postSelfStatus(request);
        } catch (PanelNotConfiguredException | PanelApiException ignored) {
            // The next push tries again; the fleet refresh already reports panel problems.
        }
    }
}
