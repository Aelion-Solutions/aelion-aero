package com.aelion.aero.module;

import java.util.UUID;

/** An online player. */
public interface ModulePlayer extends ModuleSender {

    /** @return player id */
    UUID id();
}
