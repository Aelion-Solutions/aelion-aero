package com.aelion.aero.module;

import com.aelion.aero.api.AeroFleetService;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/**
 * What a module gets from Aero. Everything registered here is removed again when the module stops;
 * registering something after that throws {@link IllegalStateException}.
 */
public interface ModuleContext {

    /** @return id from {@code aero-module.json} */
    String id();

    /** @return version from {@code aero-module.json} */
    String version();

    /** @return logger that puts the module's name in front of each line */
    ModuleLogger logger();

    /** @return the module's own folder; it exists */
    Path dataFolder();

    /**
     * Settings from {@code config.yml} in {@link #dataFolder()}. If the JAR contains a
     * {@code config.yml}, it is copied there on the first start and supplies missing values.
     *
     * @return the current settings; a reload replaces them, so do not keep this object
     */
    ModuleConfig config();

    /**
     * Fleet data and transfers. Listeners added through this object are removed when the module
     * stops. With {@code api.whitelist} on, the module needs an entry {@code module:<id>}.
     *
     * @return Aero's fleet service
     */
    AeroFleetService fleet();

    /**
     * Id of the server or proxy the module runs on. Find it in {@link #fleet()} for its name and group.
     *
     * @return id in the panel, empty if Aero is not connected to one
     */
    String serverId();

    /** @return scheduler for tasks of this module */
    ModuleScheduler scheduler();

    /**
     * Register a command. Aliases that are already taken are skipped with a warning.
     *
     * @param command command to register
     * @throws IllegalStateException if another command already has this name
     */
    void registerCommand(ModuleCommand command);

    /** @return players on this server or proxy */
    Collection<ModulePlayer> players();

    /**
     * @param id player id
     * @return the player, if online here
     */
    Optional<ModulePlayer> player(UUID id);

    /**
     * @param name exact player name, upper and lower case are the same
     * @return the player, if online here
     */
    Optional<ModulePlayer> player(String name);
}
