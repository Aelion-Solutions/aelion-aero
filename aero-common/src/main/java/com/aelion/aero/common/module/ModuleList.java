package com.aelion.aero.common.module;

import com.aelion.aero.common.json.AeroJson;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The modules the panel chose for this server, read from {@code modules.json}. One broken entry makes
 * the whole list unusable, because Aero cannot tell what was meant.
 */
final class ModuleList {

    static final String FILE_NAME = "modules.json";
    /** Refuses files with anything after the JSON object. */
    static final ObjectReader JSON =
            AeroJson.mapper().reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    static final int SCHEMA = 1;
    static final int MAX_MODULES = 64;
    private static final long MAX_BYTES = 256L * 1024L;

    static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}");
    private static final Pattern FILE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,127}\\.jar");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /** One chosen module. */
    static final class Entry {
        final String id;
        final String version;
        final String file;
        final String sha256;
        final boolean required;

        Entry(String id, String version, String file, String sha256, boolean required) {
            this.id = id;
            this.version = version;
            this.file = file;
            this.sha256 = sha256;
            this.required = required;
        }
    }

    private final List<Entry> entries;

    private ModuleList(List<Entry> entries) {
        this.entries = Collections.unmodifiableList(entries);
    }

    List<Entry> entries() {
        return entries;
    }

    /**
     * @return the list, or {@code null} if the server has none
     * @throws ModuleException if there is a list that cannot be used
     */
    static ModuleList read(Path dataFolder) throws ModuleException {
        Path file = dataFolder.resolve(FILE_NAME);
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        JsonNode root;
        try {
            if (Files.size(file) > MAX_BYTES) {
                throw new ModuleException(FILE_NAME + " is larger than " + MAX_BYTES + " bytes");
            }
            root = JSON.readTree(Files.readAllBytes(file));
        } catch (JsonProcessingException e) {
            throw new ModuleException(FILE_NAME + " is not valid JSON", e);
        } catch (IOException | RuntimeException e) {
            throw new ModuleException(FILE_NAME + " cannot be read: " + e.getClass().getSimpleName(), e);
        }
        return parse(root);
    }

    private static ModuleList parse(JsonNode root) throws ModuleException {
        if (root == null || !root.isObject()) {
            throw new ModuleException(FILE_NAME + " is not a JSON object");
        }
        JsonNode schema = root.path("schema");
        if (!schema.isInt() || schema.intValue() != SCHEMA) {
            throw new ModuleException(FILE_NAME + " has schema " + (schema.isMissingNode() ? "none" : schema)
                    + ", this Aero supports " + SCHEMA);
        }
        JsonNode modules = root.path("modules");
        if (!modules.isArray()) {
            throw new ModuleException(FILE_NAME + " has no list of modules");
        }
        if (modules.size() > MAX_MODULES) {
            throw new ModuleException(FILE_NAME + " lists more than " + MAX_MODULES + " modules");
        }
        List<Entry> entries = new ArrayList<Entry>();
        Set<String> ids = new HashSet<String>();
        Set<String> files = new HashSet<String>();
        int position = 0;
        for (JsonNode node : modules) {
            position++;
            String id = text(node, "id", ID, position);
            String version = text(node, "version", VERSION, position);
            String file = text(node, "file", FILE, position);
            String sha256 = text(node, "sha256", SHA256, position);
            JsonNode required = node.path("required");
            if (!required.isMissingNode() && !required.isBoolean()) {
                throw invalid("required", position);
            }
            if (!ids.add(id)) {
                throw new ModuleException(FILE_NAME + " lists module " + id + " twice");
            }
            // Windows and macOS treat names that only differ in case as the same file.
            if (!files.add(file.toLowerCase(Locale.ROOT))) {
                throw new ModuleException(FILE_NAME + " lists file " + file + " twice");
            }
            entries.add(new Entry(id, version, file, sha256, required.asBoolean(false)));
        }
        return new ModuleList(entries);
    }

    private static String text(JsonNode node, String field, Pattern pattern, int position) throws ModuleException {
        JsonNode value = node.path(field);
        if (!value.isTextual() || !pattern.matcher(value.textValue()).matches()) {
            throw invalid(field, position);
        }
        return value.textValue();
    }

    private static ModuleException invalid(String field, int position) {
        return new ModuleException(FILE_NAME + " has a missing or invalid \"" + field + "\" in entry " + position);
    }
}
