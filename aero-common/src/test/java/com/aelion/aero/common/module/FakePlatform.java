package com.aelion.aero.common.module;

import com.aelion.aero.module.ModuleCommand;
import com.aelion.aero.module.ModulePlayer;
import com.aelion.aero.module.ModuleScheduler;
import com.aelion.aero.module.ModuleSender;
import com.aelion.aero.module.ModuleTask;
import com.aelion.aero.module.ModuleText;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/** Platform without a server: commands and tasks land in maps and lists the test can look at. */
final class FakePlatform implements ModulePlatform {

    List<String> log = new ArrayList<String>();
    final Set<String> installed = new HashSet<String>();
    final Set<String> enabled = new HashSet<String>();
    final Map<String, ClassLoader> plugins = new HashMap<String, ClassLoader>();
    final List<Runnable> tasks = new ArrayList<Runnable>();
    final Map<String, FakeContext> commands = new HashMap<String, FakeContext>();

    @Override
    public String key() {
        return "test";
    }

    @Override
    public ClassLoader serverClassLoader() {
        return ClassLoader.getSystemClassLoader().getParent();
    }

    @Override
    public boolean isPluginInstalled(String name) {
        return installed.contains(name);
    }

    @Override
    public boolean isPluginEnabled(String name) {
        return enabled.contains(name);
    }

    @Override
    public ClassLoader pluginClassLoader(String name) {
        return plugins.get(name);
    }

    @Override
    public String serverId() {
        return "server-1";
    }

    @Override
    public ModuleContextBase createContext(ModuleContextBase.Parts parts) {
        return new FakeContext(parts);
    }

    @Override
    public void write(Level level, String message, Throwable error) {
        log.add(message);
    }

    /** Run a command as the console and return what it answered. */
    List<String> run(String name, String... args) {
        FakeSender sender = new FakeSender();
        FakeContext context = commands.get(name);
        context.runCommand(context.registered.get(name), sender, args);
        return sender.received;
    }

    final class FakeContext extends ModuleContextBase {
        private final Map<String, ModuleCommand> registered = new HashMap<String, ModuleCommand>();

        FakeContext(Parts parts) {
            super(parts);
        }

        List<String> complete(String name, String... args) {
            return completeCommand(registered.get(name), new FakeSender(), args);
        }

        @Override
        public ModuleScheduler scheduler() {
            return new ModuleScheduler() {
                @Override
                public ModuleTask run(Runnable task) {
                    return schedule(task, false);
                }

                @Override
                public ModuleTask runLater(Runnable task, Duration delay) {
                    return schedule(task, false);
                }

                @Override
                public ModuleTask runRepeating(Runnable task, Duration delay, Duration period) {
                    return schedule(task, true);
                }

                @Override
                public ModuleTask runAsync(Runnable task) {
                    return schedule(task, false);
                }
            };
        }

        private ModuleTask schedule(Runnable task, boolean repeating) {
            return scope().schedule(task, repeating, scoped -> {
                tasks.add(scoped);
                return () -> tasks.remove(scoped);
            });
        }

        @Override
        public void registerCommand(ModuleCommand command) {
            scope().requireOpen();
            registered.put(command.name(), command);
            commands.put(command.name(), this);
            scope().onClose(() -> commands.remove(command.name()));
        }

        @Override
        public Collection<ModulePlayer> players() {
            return Collections.emptyList();
        }

        @Override
        public Optional<ModulePlayer> player(UUID id) {
            return Optional.empty();
        }

        @Override
        public Optional<ModulePlayer> player(String name) {
            return Optional.empty();
        }
    }

    static final class FakeSender implements ModuleSender {
        final List<String> received = new ArrayList<String>();

        @Override
        public String name() {
            return "console";
        }

        @Override
        public boolean hasPermission(String permission) {
            return !"denied".equals(permission);
        }

        @Override
        public void send(ModuleText text) {
            received.add(text.legacyText());
        }
    }
}
