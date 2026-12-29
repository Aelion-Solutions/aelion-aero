package com.aelion.aero.common.module;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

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
    final List<String> needsPlugins;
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
        this.needs = texts(root, "needs", ModuleList.ID);
        this.needsPlugins = texts(root, "needsPlugins", PLUGIN);
    }

    /** Start class for the platform, or {@code null} if the module does not run there. */
    String mainClass(String platform) {
        JsonNode value = main.path(platform);
        return value.isTextual() && !value.textValue().trim().isEmpty() ? value.textValue().trim() : null;
    }

    static ModuleManifest read(ModuleJar jar) throws ModuleException {
        byte[] json = jar.file(FILE_NAME, MAX_BYTES);
        if (json == null) {
            throw new ModuleException("The JAR has no " + FILE_NAME);
        }
        JsonNode root;
        try {
            root = ModuleList.JSON.readTree(json);
        } catch (IOException e) {
            throw new ModuleException(FILE_NAME + " is not valid JSON", e);
        }
        if (root == null || !root.isObject()) {
            throw new ModuleException(FILE_NAME + " is not a JSON object");
        }
        return new ModuleManifest(root);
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

    private static List<String> texts(JsonNode root, String field, Pattern pattern) throws ModuleException {
        JsonNode values = root.path(field);
        if (!values.isMissingNode() && !values.isNull() && !values.isArray()) {
            throw invalid(field);
        }
        List<String> texts = new ArrayList<String>();
        for (JsonNode value : values) {
            if (!value.isTextual() || !pattern.matcher(value.textValue()).matches()) {
                throw invalid(field);
            }
            texts.add(value.textValue());
        }
        return Collections.unmodifiableList(texts);
    }

    private static ModuleException invalid(String field) {
        return new ModuleException(FILE_NAME + " has a missing or invalid \"" + field + "\"");
    }
}
