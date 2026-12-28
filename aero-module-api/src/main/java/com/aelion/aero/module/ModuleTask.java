package com.aelion.aero.module;

/** A scheduled task. */
public interface ModuleTask {

    /** Stop the task. A run that has already started goes on. */
    void cancel();

    /** @return whether the task was cancelled */
    boolean cancelled();
}
