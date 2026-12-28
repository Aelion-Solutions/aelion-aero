package com.aelion.aero.common.module;

import com.fasterxml.jackson.annotation.JsonInclude;

/** State of one module, as reported to the panel and shown by {@code /ae modules}. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ModuleStatus {

    private final String id;
    private final String version;
    private final ModuleState state;
    private final String reason;

    public ModuleStatus(String id, String version, ModuleState state, String reason) {
        this.id = id;
        this.version = version;
        this.state = state;
        this.reason = reason;
    }

    public String getId() {
        return id;
    }

    public String getVersion() {
        return version;
    }

    public String getState() {
        return state.wireName();
    }

    /** Why the module is not running, or {@code null}. */
    public String getReason() {
        return reason;
    }

    ModuleState state() {
        return state;
    }
}
