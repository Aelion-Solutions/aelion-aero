package com.aelion.aero.common.module;

/** A module or the module list cannot be used. The message is shown to operators and in the panel. */
final class ModuleException extends Exception {

    private static final long serialVersionUID = 1L;

    private final ModuleState state;

    ModuleException(String message) {
        this(ModuleState.FAILED, message, null);
    }

    ModuleException(String message, Throwable cause) {
        this(ModuleState.FAILED, message, cause);
    }

    ModuleException(ModuleState state, String message, Throwable cause) {
        super(message, cause);
        this.state = state;
    }

    ModuleState state() {
        return state;
    }
}
