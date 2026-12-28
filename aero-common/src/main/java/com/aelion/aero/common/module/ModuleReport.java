package com.aelion.aero.common.module;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Result of loading all modules of a server. */
public final class ModuleReport {

    private static final ModuleReport OFF = new ModuleReport(false, Collections.<ModuleStatus>emptyList(), null);

    private final boolean active;
    private final List<ModuleStatus> modules;
    private final String error;

    private ModuleReport(boolean active, List<ModuleStatus> modules, String error) {
        this.active = active;
        this.modules = Collections.unmodifiableList(new ArrayList<ModuleStatus>(modules));
        this.error = error;
    }

    /** The server has no module list. */
    public static ModuleReport off() {
        return OFF;
    }

    public static ModuleReport of(List<ModuleStatus> modules, String error) {
        return new ModuleReport(true, modules, error);
    }

    /** {@code false} if the server has no module list, so there is nothing to report. */
    public boolean active() {
        return active;
    }

    public List<ModuleStatus> modules() {
        return modules;
    }

    /** Why {@code modules.json} could not be used, or {@code null}. */
    public String error() {
        return error;
    }
}
