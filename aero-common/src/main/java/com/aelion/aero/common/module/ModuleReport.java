package com.aelion.aero.common.module;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Result of loading all modules of a server. */
public final class ModuleReport {

    private static final ModuleReport OFF = new ModuleReport(false, false, Collections.<ModuleStatus>emptyList(), null);
    private static final ModuleReport STARTING =
            new ModuleReport(true, true, Collections.<ModuleStatus>emptyList(), null);

    private final boolean active;
    private final boolean starting;
    private final List<ModuleStatus> modules;
    private final String error;

    private ModuleReport(boolean active, boolean starting, List<ModuleStatus> modules, String error) {
        this.active = active;
        this.starting = starting;
        this.modules = Collections.unmodifiableList(new ArrayList<ModuleStatus>(modules));
        this.error = error;
    }

    /** The server has no module list. */
    public static ModuleReport off() {
        return OFF;
    }

    /** The server has a module list, but the modules have not been started yet. */
    static ModuleReport starting() {
        return STARTING;
    }

    public static ModuleReport of(List<ModuleStatus> modules, String error) {
        return new ModuleReport(true, false, modules, error);
    }

    /** {@code false} if the server has no module list, so there is nothing to report. */
    public boolean active() {
        return active;
    }

    /** Whether the result is still to come. Do not send a status then, it would look like no modules. */
    public boolean isStarting() {
        return starting;
    }

    public List<ModuleStatus> modules() {
        return modules;
    }

    /** Why {@code modules.json} could not be used, or {@code null}. */
    public String error() {
        return error;
    }
}
