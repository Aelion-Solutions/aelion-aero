package com.aelion.aero.common.module;

import java.util.Locale;

/** What became of a module at server start. */
public enum ModuleState {
    LOADED,
    /** The JAR is not in the modules folder. */
    MISSING,
    /** The JAR is not the one the panel listed. It was not opened. */
    HASH_MISMATCH,
    /** The plugin this module replaces is still installed. */
    SKIPPED,
    FAILED;

    /** Name used in the status report. */
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
