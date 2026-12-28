package com.aelion.aero.common.module;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Class loader of one module. It finds, in this order: the API packages in Aero, the server, the
 * module's own JAR and the modules named under {@code needs}. Everything else in Aero stays hidden.
 */
public final class ModuleClassLoader extends URLClassLoader {

    static {
        registerAsParallelCapable();
    }

    private static final String AERO_PACKAGE = "com.aelion.aero.";
    private static final List<String> API_PACKAGES = Arrays.asList(
            "com.aelion.aero.api.",
            "com.aelion.aero.module.",
            // Events other plugins already listen to.
            "com.aelion.aero.bukkit.event.");

    private final String moduleId;
    private final List<String> callerNames;
    private final ClassLoader aero;
    private final List<ModuleClassLoader> needed;

    ModuleClassLoader(
            String moduleId,
            String replacesPlugin,
            URL jar,
            ClassLoader server,
            ClassLoader aero,
            List<ModuleClassLoader> needed
    ) {
        super(new URL[] {jar}, server);
        this.moduleId = moduleId;
        List<String> names = new ArrayList<String>();
        names.add("module:" + moduleId);
        if (replacesPlugin != null) {
            names.add(replacesPlugin);
        }
        this.callerNames = Collections.unmodifiableList(names);
        this.aero = aero;
        this.needed = needed;
    }

    public String moduleId() {
        return moduleId;
    }

    /** Names that {@code api.whitelist} may use for this module, {@code module:<id>} first. */
    public List<String> callerNames() {
        return callerNames;
    }

    /** Whether this module's JAR contains the class. */
    public boolean contains(String className) {
        return findResource(className.replace('.', '/') + ".class") != null;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (name.startsWith(AERO_PACKAGE)) {
            for (String api : API_PACKAGES) {
                if (name.startsWith(api)) {
                    return aero.loadClass(name);
                }
            }
            throw new ClassNotFoundException(name + " is internal to Aero and not available to modules");
        }
        try {
            return super.loadClass(name, resolve);
        } catch (ClassNotFoundException e) {
            for (ModuleClassLoader other : needed) {
                Class<?> found = other.loadOwn(name);
                if (found != null) {
                    return found;
                }
            }
            throw e;
        }
    }

    private Class<?> loadOwn(String name) throws ClassNotFoundException {
        return contains(name) ? loadClass(name) : null;
    }

    /** The module's own files win over files of the same name in the server, such as config.yml. */
    @Override
    public URL getResource(String name) {
        URL own = findResource(name);
        return own != null ? own : super.getResource(name);
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        List<URL> all = new ArrayList<URL>(Collections.list(findResources(name)));
        for (URL url : Collections.list(super.getResources(name))) {
            if (!all.contains(url)) {
                all.add(url);
            }
        }
        return Collections.enumeration(all);
    }
}
