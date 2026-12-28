package com.aelion.aero.common.module;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.ToolProvider;

/** Builds real module JARs from source and writes the matching modules.json. */
final class ModuleJars {

    private final Path work;
    private final Path aero;
    private final List<String> entries = new ArrayList<String>();

    ModuleJars(Path work, Path aero) {
        this.work = work;
        this.aero = aero;
    }

    /** One module in the making. */
    final class Jar {
        final String id;
        private String manifest;
        private String body = "";
        private String config;
        private Path classpath;
        private final Map<String, String> files = new LinkedHashMap<String, String>();

        private Jar(String id) {
            this.id = id;
            this.manifest = "\"moduleApi\": 1, \"main\": {\"test\": \"mod." + id + ".Main\"}";
        }

        /** Members of the start class. */
        Jar body(String javaSource) {
            this.body = javaSource;
            return this;
        }

        /** Replace everything in aero-module.json except id and version. */
        Jar manifest(String json) {
            this.manifest = json;
            return this;
        }

        Jar with(String json) {
            this.manifest += ", " + json;
            return this;
        }

        Jar config(String yaml) {
            this.config = yaml;
            return this;
        }

        /** Another file in the JAR. */
        Jar file(String name, String content) {
            files.put(name, content);
            return this;
        }

        Jar uses(Path otherJar) {
            this.classpath = otherJar;
            return this;
        }

        Path build() throws Exception {
            Path source = work.resolve("src-" + id).resolve("Main.java");
            Path classes = Files.createDirectories(work.resolve("classes-" + id));
            Files.createDirectories(source.getParent());
            Files.write(source, ("package mod." + id + ";\n"
                    + "import com.aelion.aero.module.*;\n"
                    + "public class Main implements AeroModule<ModuleContext> {\n"
                    + "  static ModuleContext context;\n"
                    + body + "\n}\n").getBytes(StandardCharsets.UTF_8));
            String path = System.getProperty("java.class.path")
                    + (classpath == null ? "" : java.io.File.pathSeparator + classpath);
            int result = ToolProvider.getSystemJavaCompiler().run(
                    null, null, null, "-proc:none", "-cp", path, "-d", classes.toString(), source.toString());
            if (result != 0) {
                throw new IllegalStateException("Test module " + id + " does not compile");
            }
            Path jar = Files.createDirectories(aero.resolve("modules")).resolve(id + "-1.0.0.jar");
            try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
                for (Map.Entry<String, String> file : files.entrySet()) {
                    put(zip, file.getKey(), file.getValue().getBytes(StandardCharsets.UTF_8));
                }
                put(zip, "aero-module.json", ("{\"id\": \"" + id + "\", \"version\": \"1.0.0\", " + manifest + "}")
                        .getBytes(StandardCharsets.UTF_8));
                if (config != null) {
                    put(zip, "config.yml", config.getBytes(StandardCharsets.UTF_8));
                }
                try (Stream<Path> files = Files.walk(classes)) {
                    for (Path file : files.filter(Files::isRegularFile).collect(Collectors.toList())) {
                        put(zip, classes.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
                    }
                }
            }
            return jar;
        }

        /** Build the JAR and put it on the list. */
        Path listed(boolean required) throws Exception {
            Path jar = build();
            list(id, "1.0.0", jar.getFileName().toString(), sha256(jar), required);
            return jar;
        }
    }

    Jar module(String id) {
        return new Jar(id);
    }

    void list(String id, String version, String file, String sha256, boolean required) throws IOException {
        entries.add("{\"id\": \"" + id + "\", \"version\": \"" + version + "\", \"file\": \"" + file
                + "\", \"sha256\": \"" + sha256 + "\", \"required\": " + required + "}");
        writeList("{\"schema\": 1, \"modules\": [" + String.join(", ", entries) + "]}");
    }

    void writeList(String json) throws IOException {
        Files.createDirectories(aero);
        Files.write(aero.resolve("modules.json"), json.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256(Path file) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    private static void put(ZipOutputStream zip, String name, byte[] content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }
}
