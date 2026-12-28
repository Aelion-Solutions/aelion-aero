package com.aelion.aero.common.module;

import com.aelion.aero.common.json.AeroJson;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;

/** {@code aero-module.json} from a module JAR. */
final class ModuleManifest {

    static final String FILE_NAME = "aero-module.json";
    private static final int MAX_BYTES = 64 * 1024;
    private static final Pattern MIN_AERO = Pattern.compile("\\d{1,6}\\.\\d{1,6}\\.\\d{1,6}");
    /** Also used as a folder name, so it must not contain separators or start with a dot. */
    private static final Pattern PLUGIN = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_. -]{0,63}");

    final String id;
    final String name;
    final String version;
    final int moduleApi;
    final String minAero;
    final List<String> needs;
    final String replacesPlugin;
    private final JsonNode main;

    private ModuleManifest(JsonNode root) throws ModuleException {
        this.id = text(root, "id", ModuleList.ID, true);
        this.version = text(root, "version", ModuleList.VERSION, true);
        JsonNode displayName = root.path("name");
        this.name = displayName.isTextual() && !displayName.textValue().trim().isEmpty()
                ? displayName.textValue().trim()
                : id;
        JsonNode api = root.path("moduleApi");
        if (!api.isInt()) {
            throw invalid("moduleApi");
        }
        this.moduleApi = api.intValue();
        this.minAero = text(root, "minAero", MIN_AERO, false);
        this.replacesPlugin = text(root, "replacesPlugin", PLUGIN, false);
        this.main = root.path("main");
        if (!main.isObject()) {
            throw invalid("main");
        }
        List<String> ids = new ArrayList<String>();
        JsonNode needed = root.path("needs");
        if (!needed.isMissingNode() && !needed.isNull() && !needed.isArray()) {
            throw invalid("needs");
        }
        for (JsonNode need : needed) {
            if (!need.isTextual() || !ModuleList.ID.matcher(need.textValue()).matches()) {
                throw invalid("needs");
            }
            ids.add(need.textValue());
        }
        this.needs = Collections.unmodifiableList(ids);
    }

    /** Start class for the platform, or {@code null} if the module does not run there. */
    String mainClass(String platform) {
        JsonNode value = main.path(platform);
        return value.isTextual() && !value.textValue().trim().isEmpty() ? value.textValue().trim() : null;
    }

    static ModuleManifest read(Path jar) throws ModuleException {
        try (JarFile file = new JarFile(jar.toFile())) {
            ZipEntry entry = file.getEntry(FILE_NAME);
            if (entry == null) {
                throw new ModuleException("The JAR has no " + FILE_NAME);
            }
            JsonNode root;
            try (InputStream in = file.getInputStream(entry)) {
                root = AeroJson.mapper().readTree(readLimited(in));
            }
            if (root == null || !root.isObject()) {
                throw new ModuleException(FILE_NAME + " is not a JSON object");
            }
            return new ModuleManifest(root);
        } catch (JsonProcessingException e) {
            throw new ModuleException(FILE_NAME + " is not valid JSON", e);
        } catch (IOException e) {
            throw new ModuleException("The JAR cannot be opened: " + e.getMessage(), e);
        }
    }

    private static byte[] readLimited(InputStream in) throws IOException, ModuleException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            if (out.size() > MAX_BYTES) {
                throw new ModuleException(FILE_NAME + " is larger than " + MAX_BYTES + " bytes");
            }
        }
        return out.toByteArray();
    }

    private static String text(JsonNode root, String field, Pattern pattern, boolean needed) throws ModuleException {
        JsonNode value = root.path(field);
        if (!needed && (value.isMissingNode() || value.isNull())) {
            return null;
        }
        if (!value.isTextual() || !pattern.matcher(value.textValue()).matches()) {
            throw invalid(field);
        }
        return value.textValue();
    }

    private static ModuleException invalid(String field) {
        return new ModuleException(FILE_NAME + " has a missing or invalid \"" + field + "\"");
    }
}
