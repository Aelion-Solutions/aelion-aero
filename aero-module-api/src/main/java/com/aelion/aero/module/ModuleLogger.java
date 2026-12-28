package com.aelion.aero.module;

/** Writes to the server log with the module's name in front. */
public interface ModuleLogger {

    /** @param message message */
    void info(String message);

    /** @param message message */
    void warn(String message);

    /**
     * @param message message
     * @param error   cause, logged with its stack trace
     */
    void warn(String message, Throwable error);

    /**
     * @param message message
     * @param error   cause, logged with its stack trace; may be {@code null}
     */
    void error(String message, Throwable error);
}
