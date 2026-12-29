package com.aelion.aero.common.module;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;

/**
 * Class loader of one module. It finds, in this order: the API packages in Aero, the server, the
 * module's own JAR, the modules named under {@code needs} and the plugins named under
 * {@code needsPlugins}. Everything else in Aero stays hidden.
 *
 * <p>It works from the checked content of the JAR and never opens a file. That also means that a
 * {@code Class-Path} in the JAR's manifest loads nothing.
 */
public final class ModuleClassLoader extends ClassLoader {

    static {
        registerAsParallelCapable();
    }

    private static final String AERO_PACKAGE = "com.aelion.aero.";
    private static final List<String> API_PACKAGES = Arrays.asList(
            "com.aelion.aero.api.",
            "com.aelion.aero.module.",
            // Events other plugins already listen to.
            "com.aelion.aero.bukkit.event.");
    private static final String PROTOCOL = "aero-module";

    private final String moduleId;
    private final List<String> callerNames;
    private final Map<String, byte[]> files;
    private final ClassLoader server;
    private final ClassLoader aero;
    private final List<ModuleClassLoader> needed;
    private final List<ClassLoader> plugins;
    private final ProtectionDomain domain;
    private final URLStreamHandler handler = new URLStreamHandler() {
        @Override
        protected URLConnection openConnection(URL url) {
            return new ResourceConnection(url);
        }

        /** The host is the module's id. Comparing two URLs must not ask DNS for it. */
        @Override
        protected InetAddress getHostAddress(URL url) {
            return null;
        }
    };

    ModuleClassLoader(
            String moduleId,
            String replacesPlugin,
            Map<String, byte[]> files,
            URL origin,
            ClassLoader server,
            ClassLoader aero,
            List<ModuleClassLoader> needed,
            List<ClassLoader> plugins
    ) {
        super(server);
        this.moduleId = moduleId;
        List<String> names = new ArrayList<String>();
        names.add("module:" + moduleId);
        if (replacesPlugin != null) {
            names.add(replacesPlugin);
        }
        this.callerNames = Collections.unmodifiableList(names);
        this.files = files;
        this.server = server;
        this.aero = aero;
        this.needed = needed;
        this.plugins = plugins;
        this.domain = new ProtectionDomain(new CodeSource(origin, (Certificate[]) null), null, this, null);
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
        return files.containsKey(classFile(className));
    }

    private static String classFile(String className) {
        return className.replace('.', '/') + ".class";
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
                if (other.contains(name)) {
                    return other.loadClass(name);
                }
            }
            for (ClassLoader plugin : plugins) {
                try {
                    return plugin.loadClass(name);
                } catch (ClassNotFoundException notThere) {
                    // Maybe in the next one.
                }
            }
            throw e;
        }
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        byte[] code = files.get(classFile(name));
        if (code == null) {
            throw new ClassNotFoundException(name);
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            try {
                definePackage(name.substring(0, dot), null, null, null, null, null, null, null);
            } catch (IllegalArgumentException e) {
                // An earlier class already defined it.
            }
        }
        return defineClass(name, code, 0, code.length, domain);
    }

    /** The module's own files win over files of the same name in the server, such as config.yml. */
    @Override
    public URL getResource(String name) {
        URL own = findResource(name);
        return own != null ? own : super.getResource(name);
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        List<URL> all = new ArrayList<URL>();
        URL own = findResource(name);
        if (own != null) {
            all.add(own);
        }
        if (server != null) {
            all.addAll(Collections.list(server.getResources(name)));
        }
        return Collections.enumeration(all);
    }

    @Override
    protected URL findResource(String name) {
        if (!files.containsKey(name)) {
            return null;
        }
        try {
            String path = new URI(null, null, "/" + name, null).getRawPath();
            return new URL(PROTOCOL, moduleId, -1, path, handler);
        } catch (URISyntaxException | MalformedURLException e) {
            return null;
        }
    }

    @Override
    protected Enumeration<URL> findResources(String name) {
        URL own = findResource(name);
        return Collections.enumeration(own == null
                ? Collections.<URL>emptyList() : Collections.singletonList(own));
    }

    private final class ResourceConnection extends URLConnection {
        private byte[] content;

        ResourceConnection(URL url) {
            super(url);
        }

        @Override
        public void connect() throws IOException {
            if (content != null) {
                return;
            }
            try {
                content = files.get(new URI(url.getPath()).getPath().substring(1));
            } catch (URISyntaxException | RuntimeException e) {
                throw new IOException("Invalid resource " + url, e);
            }
            if (content == null) {
                throw new FileNotFoundException(url.toString());
            }
            connected = true;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            connect();
            return new ByteArrayInputStream(content);
        }

        @Override
        public long getContentLengthLong() {
            return content == null ? -1L : content.length;
        }
    }
}
