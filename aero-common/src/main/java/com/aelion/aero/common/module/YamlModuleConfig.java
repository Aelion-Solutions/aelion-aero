package com.aelion.aero.common.module;

import com.aelion.aero.common.config.AeroConfigLoader;
import com.aelion.aero.module.ModuleConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Settings of a module: its {@code config.yml} on top of the one in the JAR. */
final class YamlModuleConfig implements ModuleConfig {

    static final String FILE_NAME = "config.yml";

    private final Map<?, ?> values;

    private YamlModuleConfig(Map<?, ?> values) {
        this.values = values;
    }

    static ModuleConfig empty() {
        return new YamlModuleConfig(Collections.emptyMap());
    }

    /**
     * @param defaults {@code config.yml} from the JAR, or {@code null}
     */
    static ModuleConfig load(Path dataFolder, byte[] defaults) throws ModuleException {
        Path file = dataFolder.resolve(FILE_NAME);
        try {
            if (defaults != null && Files.notExists(file)) {
                Files.write(file, defaults);
            }
            Map<String, Object> merged = new LinkedHashMap<String, Object>();
            if (defaults != null) {
                merged.putAll(AeroConfigLoader.parseYamlMap(defaults, FILE_NAME + " in the JAR"));
            }
            if (Files.exists(file)) {
                merged = merge(merged, AeroConfigLoader.parseYamlMap(Files.readAllBytes(file), FILE_NAME));
            }
            return new YamlModuleConfig(merged);
        } catch (IOException e) {
            throw new ModuleException(e.getMessage(), e);
        }
    }

    private static Map<String, Object> merge(Map<?, ?> defaults, Map<?, ?> set) {
        Map<String, Object> merged = new LinkedHashMap<String, Object>();
        for (Map.Entry<?, ?> entry : defaults.entrySet()) {
            merged.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        for (Map.Entry<?, ?> entry : set.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            Object fallback = merged.get(key);
            merged.put(key, value instanceof Map && fallback instanceof Map
                    ? merge((Map<?, ?>) fallback, (Map<?, ?>) value)
                    : value);
        }
        return merged;
    }

    private Object find(String path) {
        Object current = values;
        for (String key : path.split("\\.")) {
            if (!(current instanceof Map)) {
                return null;
            }
            current = ((Map<?, ?>) current).get(key);
        }
        return current;
    }

    @Override
    public boolean has(String path) {
        return find(path) != null;
    }

    @Override
    public String string(String path, String fallback) {
        Object value = find(path);
        return isScalar(value) ? value.toString() : fallback;
    }

    @Override
    public int integer(String path, int fallback) {
        Object value = find(path);
        if (value instanceof Integer) {
            return (Integer) value;
        }
        if (value instanceof String) {
            try {
                return Integer.parseInt(((String) value).trim());
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
        return fallback;
    }

    @Override
    public double decimal(String path, double fallback) {
        Object value = find(path);
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof String) {
            try {
                return Double.parseDouble(((String) value).trim());
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
        return fallback;
    }

    @Override
    public boolean bool(String path, boolean fallback) {
        Object value = find(path);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if ("true".equalsIgnoreCase(String.valueOf(value))) {
            return true;
        }
        return "false".equalsIgnoreCase(String.valueOf(value)) ? false : fallback;
    }

    @Override
    public List<String> strings(String path) {
        List<String> found = new ArrayList<String>();
        Object value = find(path);
        if (value instanceof List) {
            for (Object entry : (List<?>) value) {
                if (isScalar(entry)) {
                    found.add(entry.toString());
                }
            }
        }
        return found;
    }

    @Override
    public ModuleConfig section(String path) {
        Object value = find(path);
        return value instanceof Map ? new YamlModuleConfig((Map<?, ?>) value) : empty();
    }

    @Override
    public List<ModuleConfig> sections(String path) {
        List<ModuleConfig> found = new ArrayList<ModuleConfig>();
        Object value = find(path);
        if (value instanceof List) {
            for (Object entry : (List<?>) value) {
                if (entry instanceof Map) {
                    found.add(new YamlModuleConfig((Map<?, ?>) entry));
                }
            }
        }
        return found;
    }

    @Override
    public Set<String> keys() {
        Set<String> keys = new LinkedHashSet<String>();
        for (Object key : values.keySet()) {
            keys.add(String.valueOf(key));
        }
        return keys;
    }

    private static boolean isScalar(Object value) {
        return value instanceof String || value instanceof Number || value instanceof Boolean;
    }
}
