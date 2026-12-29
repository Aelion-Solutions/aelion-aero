package com.aelion.aero.common.module;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.module.ModuleCommand;
import com.aelion.aero.module.ModuleConfig;
import com.aelion.aero.module.ModuleContext;
import com.aelion.aero.module.ModuleLogger;
import com.aelion.aero.module.ModuleSender;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/** The parts of a module's context that are the same on every platform. */
public abstract class ModuleContextBase implements ModuleContext {

    /** What the loader hands over for one module. */
    public static final class Parts {
        final ModuleManifest manifest;
        final Path dataFolder;
        final ModuleScope scope;
        final AeroFleetService fleet;
        final Supplier<String> serverId;
        final ModuleConfig config;

        Parts(
                ModuleManifest manifest,
                Path dataFolder,
                ModuleScope scope,
                AeroFleetService fleet,
                Supplier<String> serverId,
                ModuleConfig config
        ) {
            this.manifest = manifest;
            this.dataFolder = dataFolder;
            this.scope = scope;
            this.fleet = fleet;
            this.serverId = serverId;
            this.config = config;
        }
    }

    private static final String COMMAND_FAILED = "§cSomething went wrong. The server log has the details.";
    private static final String NO_PERMISSION = "§cYou do not have permission to do that.";

    private final Parts parts;
    private final ModuleLogger logger;
    private volatile ModuleConfig config;

    protected ModuleContextBase(Parts parts) {
        this.parts = parts;
        this.logger = parts.scope.logger();
        this.config = parts.config;
    }

    protected final ModuleScope scope() {
        return parts.scope;
    }

    final void replaceConfig(ModuleConfig next) {
        config = next;
    }

    @Override
    public final String id() {
        return parts.manifest.id;
    }

    @Override
    public final String version() {
        return parts.manifest.version;
    }

    @Override
    public final ModuleLogger logger() {
        return logger;
    }

    @Override
    public final Path dataFolder() {
        return parts.dataFolder;
    }

    @Override
    public final ModuleConfig config() {
        return config;
    }

    @Override
    public final AeroFleetService fleet() {
        return parts.fleet;
    }

    @Override
    public final String serverId() {
        return parts.serverId.get();
    }

    /** Run a module's command for a sender, checking the permission first. */
    protected final void runCommand(ModuleCommand command, ModuleSender sender, String[] args) {
        if (!mayUse(command, sender)) {
            sender.send(NO_PERMISSION);
            return;
        }
        boolean ok = scope().call("/" + command.name(), false, () -> {
            command.handler().run(sender, args == null ? new String[0] : args);
            return true;
        });
        if (!ok) {
            sender.send(COMMAND_FAILED);
        }
    }

    /** Suggestions for the last word, filtered by what is already typed. */
    protected final List<String> completeCommand(ModuleCommand command, ModuleSender sender, String[] args) {
        if (command.completer() == null || !mayUse(command, sender)) {
            return Collections.emptyList();
        }
        final String[] words = args == null || args.length == 0 ? new String[] {""} : args;
        List<String> suggested = scope().call("completing /" + command.name(), null,
                () -> command.completer().complete(sender, words));
        if (suggested == null) {
            return Collections.emptyList();
        }
        String typed = words[words.length - 1].toLowerCase(Locale.ROOT);
        List<String> matching = new ArrayList<String>();
        for (String suggestion : suggested) {
            if (suggestion != null && suggestion.toLowerCase(Locale.ROOT).startsWith(typed)) {
                matching.add(suggestion);
            }
        }
        return matching;
    }

    protected static boolean mayUse(ModuleCommand command, ModuleSender sender) {
        return command.permission() == null || sender.hasPermission(command.permission());
    }
}
