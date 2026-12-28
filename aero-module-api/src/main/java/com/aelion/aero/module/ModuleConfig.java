package com.aelion.aero.module;

import java.util.List;
import java.util.Set;

/**
 * Read-only settings. Paths use dots, for example {@code invite.timeout-seconds}. A missing value or
 * one of the wrong type gives the fallback.
 */
public interface ModuleConfig {

    /**
     * @param path path of the value
     * @return whether a value is set there
     */
    boolean has(String path);

    /**
     * @param path     path of the value
     * @param fallback value to use instead
     * @return text; numbers and booleans are turned into text
     */
    String string(String path, String fallback);

    /**
     * @param path     path of the value
     * @param fallback value to use instead
     * @return whole number
     */
    int integer(String path, int fallback);

    /**
     * @param path     path of the value
     * @param fallback value to use instead
     * @return number
     */
    double decimal(String path, double fallback);

    /**
     * @param path     path of the value
     * @param fallback value to use instead
     * @return {@code true} or {@code false}
     */
    boolean bool(String path, boolean fallback);

    /**
     * @param path path of the list
     * @return entries as text, empty if there is no list
     */
    List<String> strings(String path);

    /**
     * @param path path of the section
     * @return the section, empty if there is none
     */
    ModuleConfig section(String path);

    /**
     * @param path path of a list whose entries are sections
     * @return the sections, empty if there is no list; other entries are left out
     */
    List<ModuleConfig> sections(String path);

    /** @return names of the values directly in this section */
    Set<String> keys();
}
