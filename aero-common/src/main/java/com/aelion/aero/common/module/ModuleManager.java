package com.aelion.aero.common.module;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.common.AeroVersion;
import com.aelion.aero.common.util.Strings;
import com.aelion.aero.module.AeroModule;
import com.aelion.aero.module.ModuleConfig;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads the modules from {@code modules.json} when the server starts and stops them when it stops.
 * Without that file and without {@code modules.local}, it does nothing at all.
 */
public final class ModuleManager {

    /** Version of the module API this Aero offers, matched against {@code moduleApi} in the JAR. */
    public static final int MODULE_API = 1;
    /** Prefix that tells a required module from a required plugin in the readiness check. */
    public static final String REQUIRED_PREFIX = "module:";

    private static final String FOLDER = "modules";
    private static final int MAX_REASON_BYTES = 256;
    private static final int MAX_DEFAULT_CONFIG_BYTES = 256 * 1024;
    private static final Pattern RELEASE = Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+)");

    /** A module on its way from the list to running. */
    private static final class Slot {
        final String id;
        final ModuleList.Entry entry;
        String version = "";
        /** Only until the module has started; its class loader keeps what it needs. */
        ModuleJar jar;
        Path file;
        byte[] defaultConfig;
        volatile ModuleManifest manifest;
        volatile ModuleState state;
        String reason;
        ModuleClassLoader loader;
        ModuleScope scope;
        ModuleContextBase context;
        AeroModule<?> module;
        boolean visiting;

        /** @param entry entry from modules.json, or {@code null} for a module from modules.local */
        Slot(String id, ModuleList.Entry entry) {
            this.id = id;
            this.entry = entry;
            if (entry != null) {
                version = entry.version;
            }
        }
    }

    private final Path dataFolder;
    private final Path modulesFolder;
    private final ModulePlatform platform;
    private final String aeroVersion;
    private final boolean active;
    private final String listError;
    private final Map<String, Slot> slots = new TreeMap<String, Slot>();
    private final List<Slot> started = new ArrayList<Slot>();
    /** Loaders this manager made, see {@link #owns}. */
    private final Set<ModuleClassLoader> loaders =
            Collections.newSetFromMap(new ConcurrentHashMap<ModuleClassLoader, Boolean>());
    private volatile ModuleReport report;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile boolean stopped;
    /** Module whose code ran last, to name it if it hangs. */
    private volatile String running;
    /** Changed by tests. */
    long stopTimeoutMs = 5_000L;

    /**
     * Reads the list, but loads nothing yet.
     *
     * @param localModules ids from {@code modules.local}
     */
    public ModuleManager(Path dataFolder, Collection<String> localModules, ModulePlatform platform) {
        this(dataFolder, localModules, platform, AeroVersion.VERSION);
    }

    ModuleManager(Path dataFolder, Collection<String> localModules, ModulePlatform platform, String aeroVersion) {
        this.dataFolder = dataFolder;
        this.modulesFolder = dataFolder.resolve(FOLDER);
        this.platform = platform;
        this.aeroVersion = aeroVersion;
        ModuleList list = null;
        String error = null;
        try {
            list = ModuleList.read(dataFolder);
        } catch (ModuleException e) {
            error = shorten(e.getMessage());
            platform.write(Level.SEVERE, "No modules loaded: " + error, null);
        }
        this.listError = error;
        this.active = list != null || error != null || !localModules.isEmpty();
        this.report = active ? ModuleReport.starting() : ModuleReport.off();
        if (list != null) {
            for (ModuleList.Entry entry : list.entries()) {
                slots.put(entry.id, new Slot(entry.id, entry));
            }
        }
        for (String id : localModules) {
            if (!ModuleList.ID.matcher(id).matches()) {
                platform.write(Level.WARNING, "modules.local has an invalid module id: "
                        + Strings.sanitizeForLog(id, 64), null);
            } else if (!slots.containsKey(id)) {
                slots.put(id, new Slot(id, null));
            }
        }
    }

    /** What the readiness check has to wait for, empty if no module is required. */
    public Set<String> required() {
        Set<String> names = new LinkedHashSet<String>();
        if (listError != null) {
            names.add(ModuleList.FILE_NAME);
        }
        for (Slot slot : slots.values()) {
            if (slot.entry != null && slot.entry.required) {
                names.add(REQUIRED_PREFIX + slot.id);
            }
        }
        return names;
    }

    /**
     * Whether something the readiness check asks for is there.
     *
     * @param name an entry of {@link #required()}, or the name of a plugin a module may replace
     */
    public boolean provides(String name) {
        if (ModuleList.FILE_NAME.equals(name)) {
            return listError == null;
        }
        if (name.startsWith(REQUIRED_PREFIX)) {
            Slot slot = slots.get(name.substring(REQUIRED_PREFIX.length()));
            if (slot == null) {
                return false;
            }
            return slot.state == ModuleState.LOADED
                    || (slot.state == ModuleState.SKIPPED && platform.isPluginEnabled(slot.manifest.replacesPlugin));
        }
        for (Slot slot : slots.values()) {
            if (slot.state == ModuleState.LOADED && name.equalsIgnoreCase(slot.manifest.replacesPlugin)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether this manager made the class loader. The access check asks, since
     * other plugins can create a manager for modules of their own.
     */
    public boolean owns(ModuleClassLoader loader) {
        return loaders.contains(loader);
    }

    /** Result of {@link #start}. */
    public ModuleReport report() {
        return report;
    }

    /** Load and start all modules. A module that fails does not stop the others. */
    public void start(AeroFleetService fleet) {
        if (!active) {
            return;
        }
        lock.lock();
        try {
            startAll(fleet);
            if (stopped) {
                stopStarted();
            }
        } finally {
            lock.unlock();
        }
    }

    private void startAll(AeroFleetService fleet) {
        for (Slot slot : slots.values()) {
            try {
                prepare(slot);
            } catch (Throwable e) {
                reject(slot, asModuleException("Could not be checked", e));
            }
        }
        for (Slot slot : slots.values()) {
            startWithNeeds(slot, fleet);
        }
        for (Slot slot : slots.values()) {
            slot.jar = null;
        }
        List<ModuleStatus> statuses = new ArrayList<ModuleStatus>();
        for (Slot slot : slots.values()) {
            statuses.add(new ModuleStatus(
                    slot.id, slot.version.isEmpty() ? null : slot.version, slot.state, slot.reason));
        }
        report = ModuleReport.of(statuses, listError);
    }

    /** Stop all modules, the ones started last first. */
    public void stop() {
        stopped = true;
        if (!lockForStop()) {
            platform.write(Level.WARNING, "Module " + running + " is still busy, so the modules are not stopped"
                    + " properly", null);
            return; // If the module ever returns, start() or reload() stops them.
        }
        try {
            stopStarted();
        } finally {
            lock.unlock();
        }
    }

    /** Module code may hang, for example on a database. That must not keep the server from stopping. */
    private boolean lockForStop() {
        try {
            return lock.tryLock(stopTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return lock.tryLock();
        }
    }

    private void stopStarted() {
        while (!started.isEmpty()) {
            Slot slot = started.remove(started.size() - 1);
            slot.scope.call("stopping", null, () -> {
                slot.module.disable();
                return null;
            });
            slot.scope.close();
        }
    }

    /**
     * Read a module's settings again.
     *
     * @return {@code null} if it worked, else what went wrong
     */
    public String reload(String id) {
        if (!lock.tryLock()) {
            return "Module " + running + " is still busy.";
        }
        try {
            return reloadLocked(id);
        } finally {
            if (stopped) {
                stopStarted();
            }
            lock.unlock();
        }
    }

    private String reloadLocked(String id) {
        Slot slot = slots.get(id);
        if (slot == null || !started.contains(slot)) {
            return "Module " + id + " is not running.";
        }
        running = id;
        ModuleConfig previous = slot.context.config();
        try {
            slot.context.replaceConfig(YamlModuleConfig.load(slot.context.dataFolder(), slot.defaultConfig));
            slot.scope.callOrThrow(() -> {
                slot.module.reload();
                return null;
            });
            return null;
        } catch (Throwable e) {
            slot.context.replaceConfig(previous);
            ModuleScope.write(platform, Level.WARNING, "Could not reload module " + id, e);
            return "Module " + id + " could not be reloaded: " + describe(e);
        }
    }

    /** Checks everything that can be checked without running module code. */
    private void prepare(Slot slot) throws ModuleException {
        if (slot.entry == null) {
            findLocalJar(slot);
        } else {
            slot.file = modulesFolder.resolve(slot.entry.file);
            if (!Files.isRegularFile(slot.file)) {
                throw new ModuleException(ModuleState.MISSING, slot.entry.file + " is not in the modules folder", null);
            }
            slot.jar = ModuleJar.read(slot.file);
            if (!slot.entry.sha256.equals(slot.jar.sha256())) {
                throw new ModuleException(ModuleState.HASH_MISMATCH,
                        slot.entry.file + " does not match sha256 in " + ModuleList.FILE_NAME, null);
            }
            slot.manifest = ModuleManifest.read(slot.jar);
            if (!slot.manifest.id.equals(slot.id) || !slot.manifest.version.equals(slot.entry.version)) {
                throw new ModuleException("The JAR contains " + slot.manifest.id + " " + slot.manifest.version
                        + ", not " + slot.id + " " + slot.entry.version);
            }
        }
        ModuleManifest manifest = slot.manifest;
        if (manifest.moduleApi != MODULE_API) {
            throw new ModuleException("Needs module API " + manifest.moduleApi + ", this Aero has " + MODULE_API);
        }
        if (manifest.minAero != null && isOlder(aeroVersion, manifest.minAero)) {
            throw new ModuleException("Needs Aero " + manifest.minAero + " or newer, this is " + aeroVersion);
        }
        if (manifest.mainClass(platform.key()) == null) {
            throw new ModuleException("Does not run on " + platform.key());
        }
        if (manifest.replacesPlugin != null && platform.isPluginInstalled(manifest.replacesPlugin)) {
            throw new ModuleException(ModuleState.SKIPPED,
                    "The plugin " + manifest.replacesPlugin + " is still installed", null);
        }
    }

    private void findLocalJar(Slot slot) throws ModuleException {
        if (Files.isDirectory(modulesFolder)) {
            try (DirectoryStream<Path> jars = Files.newDirectoryStream(modulesFolder, "*.jar")) {
                for (Path file : jars) {
                    ModuleJar jar;
                    ModuleManifest manifest;
                    try {
                        jar = ModuleJar.read(file);
                        manifest = ModuleManifest.read(jar);
                    } catch (ModuleException e) {
                        continue; // Not the JAR we look for; other files in the folder are ignored.
                    }
                    if (!manifest.id.equals(slot.id)) {
                        continue;
                    }
                    if (slot.jar != null) {
                        throw new ModuleException("Several JARs in the modules folder contain " + slot.id);
                    }
                    slot.file = file;
                    slot.jar = jar;
                    slot.manifest = manifest;
                    slot.version = manifest.version;
                }
            } catch (IOException | DirectoryIteratorException e) {
                throw new ModuleException("The modules folder cannot be read", e);
            }
        }
        if (slot.jar == null) {
            throw new ModuleException(ModuleState.MISSING, "No JAR in the modules folder contains " + slot.id, null);
        }
    }

    private void startWithNeeds(Slot slot, AeroFleetService fleet) {
        if (slot.state != null) {
            return;
        }
        slot.visiting = true;
        try {
            if (stopped) {
                throw new ModuleException("Aero is stopping");
            }
            List<ModuleClassLoader> needed = new ArrayList<ModuleClassLoader>();
            for (String id : slot.manifest.needs) {
                Slot other = slots.get(id);
                if (other != null && other.visiting) {
                    throw new ModuleException("Needs " + id + ", which in turn needs this module");
                }
                if (other != null) {
                    startWithNeeds(other, fleet);
                }
                if (other == null || other.state != ModuleState.LOADED) {
                    throw new ModuleException("Needs module " + id + ", which is not running");
                }
                needed.add(other.loader);
            }
            start(slot, needed, fleet);
            slot.state = ModuleState.LOADED;
            started.add(slot);
            platform.write(Level.INFO, "Module " + slot.id + " " + slot.version + " loaded", null);
        } catch (ModuleException e) {
            reject(slot, e);
        } finally {
            slot.visiting = false;
        }
    }

    private void start(Slot slot, List<ModuleClassLoader> needed, AeroFleetService fleet) throws ModuleException {
        ModuleManifest manifest = slot.manifest;
        List<ClassLoader> plugins = pluginLoaders(manifest);
        try {
            slot.defaultConfig = slot.jar.file(YamlModuleConfig.FILE_NAME, MAX_DEFAULT_CONFIG_BYTES);
            Path folder = createDataFolder(manifest);
            slot.loader = new ModuleClassLoader(
                    manifest.id,
                    manifest.replacesPlugin,
                    slot.jar.files(),
                    slot.file.toUri().toURL(),
                    platform.serverClassLoader(),
                    AeroModule.class.getClassLoader(),
                    needed,
                    plugins);
            loaders.add(slot.loader);
            slot.scope = new ModuleScope(slot.loader, manifest.name, platform);
            slot.context = platform.createContext(new ModuleContextBase.Parts(
                    manifest,
                    folder,
                    slot.scope,
                    new ModuleFleet(fleet, slot.loader, slot.scope),
                    platform::serverId,
                    YamlModuleConfig.load(folder, slot.defaultConfig)));
            running = slot.id;
            slot.scope.callOrThrow(() -> {
                Class<?> main = Class.forName(manifest.mainClass(platform.key()), true, slot.loader);
                if (!AeroModule.class.isAssignableFrom(main)) {
                    throw new ModuleException(main.getName() + " does not implement AeroModule");
                }
                slot.module = (AeroModule<?>) main.getConstructor().newInstance();
                enable(slot.module, slot.context);
                return null;
            });
        } catch (Throwable e) {
            if (slot.scope != null) {
                slot.scope.close();
            }
            throw asModuleException("Could not start", e);
        }
    }

    private List<ClassLoader> pluginLoaders(ModuleManifest manifest) throws ModuleException {
        List<ClassLoader> plugins = new ArrayList<ClassLoader>();
        for (String name : manifest.needsPlugins) {
            ClassLoader plugin = platform.pluginClassLoader(name);
            if (plugin == null) {
                throw new ModuleException("Needs the plugin " + name + ", which is not installed");
            }
            plugins.add(plugin);
        }
        return plugins;
    }

    @SuppressWarnings("unchecked")
    private static void enable(AeroModule<?> module, ModuleContextBase context) throws Exception {
        ((AeroModule<ModuleContextBase>) module).enable(context);
    }

    private void reject(Slot slot, ModuleException error) {
        slot.state = error.state();
        slot.reason = shorten(error.getMessage());
        boolean skipped = slot.state == ModuleState.SKIPPED;
        ModuleScope.write(platform, skipped ? Level.WARNING : Level.SEVERE,
                "Module " + slot.id + (skipped ? " skipped: " : " not loaded: ") + slot.reason, error.getCause());
    }

    /**
     * Creates the module's folder. The first time, it takes over the files of the plugin the module
     * replaces; the originals stay where they are.
     */
    private Path createDataFolder(ModuleManifest manifest) throws IOException {
        Path folder = modulesFolder.resolve(manifest.id);
        if (Files.isDirectory(folder)) {
            return folder;
        }
        Path old = manifest.replacesPlugin == null ? null : pluginFolder(manifest.replacesPlugin);
        if (old == null) {
            if (manifest.replacesPlugin != null) {
                platform.write(Level.INFO, "Module " + manifest.id + " starts with new settings, "
                        + manifest.replacesPlugin + " left no files", null);
            }
            return Files.createDirectories(folder);
        }
        // Copy under another name first, so that a half finished copy is never taken for the real one.
        Path partial = modulesFolder.resolve("." + manifest.id + ".copying");
        deleteRecursively(partial);
        copyRecursively(old.toRealPath(), partial);
        Files.move(partial, folder);
        platform.write(Level.INFO, "Copied the files of " + manifest.replacesPlugin
                + " to " + dataFolder.relativize(folder), null);
        return folder;
    }

    /** Folder of another plugin, or {@code null}. Velocity names it after the id, in lower case. */
    private Path pluginFolder(String plugin) throws IOException {
        Path plugins = dataFolder.toAbsolutePath().getParent();
        Path found = null;
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(plugins, Files::isDirectory)) {
            for (Path candidate : folders) {
                String name = candidate.getFileName().toString();
                if (name.equals(plugin)) {
                    return candidate;
                }
                if (name.equalsIgnoreCase(plugin)) {
                    found = candidate;
                }
            }
        } catch (DirectoryIteratorException e) {
            throw e.getCause();
        }
        return found;
    }

    private static void copyRecursively(final Path from, final Path to) throws IOException {
        Files.createDirectories(to);
        Files.walkFileTree(from, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isRegularFile()) {
                    Files.copy(file, to.resolve(from.relativize(file).toString()));
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteRecursively(Path folder) throws IOException {
        if (Files.notExists(folder)) {
            return;
        }
        Files.walkFileTree(folder, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) {
                    throw error;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Whether {@code version} is lower than {@code minimum}. Unknown version formats count as lower. */
    static boolean isOlder(String version, String minimum) {
        Matcher have = RELEASE.matcher(version);
        Matcher need = RELEASE.matcher(minimum);
        if (!have.find() || !need.find()) {
            return true;
        }
        for (int i = 1; i <= 3; i++) {
            int compared = Long.compare(Long.parseLong(have.group(i)), Long.parseLong(need.group(i)));
            if (compared != 0) {
                return compared < 0;
            }
        }
        return false;
    }

    private static ModuleException asModuleException(String what, Throwable error) {
        return error instanceof ModuleException
                ? (ModuleException) error
                : new ModuleException(what + ": " + describe(error), error);
    }

    /**
     * What went wrong, for the panel and for chat. The message of a module's exception stays in the
     * server log, because it may contain passwords, for example from a database URL.
     */
    private static String describe(Throwable error) {
        Throwable cause = error instanceof InvocationTargetException && error.getCause() != null
                ? error.getCause()
                : error;
        return cause instanceof ModuleException
                ? cause.getMessage()
                : cause.getClass().getSimpleName() + ", the server log has the details";
    }

    /** One line that fits into the status report. */
    private static String shorten(String text) {
        String line = Strings.sanitizeForLog(text, MAX_REASON_BYTES);
        while (line.getBytes(StandardCharsets.UTF_8).length > MAX_REASON_BYTES) {
            int end = line.length() - 1;
            line = line.substring(0, Character.isLowSurrogate(line.charAt(end)) ? end - 1 : end);
        }
        return line;
    }
}
