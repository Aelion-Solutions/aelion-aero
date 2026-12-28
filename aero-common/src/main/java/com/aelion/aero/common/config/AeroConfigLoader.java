package com.aelion.aero.common.config;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.yaml.snakeyaml.LoaderOptions;

/**
 * Loads {@link AeroConfig} from operator {@code config.yml} + identity {@code aero.ae}.
 */
public final class AeroConfigLoader {

    static final long MAX_CONFIG_FILE_BYTES = 256L * 1024L;
    static final ObjectMapper YAML = createBoundedYamlMapper();

    private AeroConfigLoader() {
    }

    static ObjectMapper createBoundedYamlMapper() {
        LoaderOptions loaderOptions = new LoaderOptions();
        loaderOptions.setAllowRecursiveKeys(false);
        loaderOptions.setMaxAliasesForCollections(25);
        loaderOptions.setCodePointLimit((int) MAX_CONFIG_FILE_BYTES);
        YAMLFactory factory = YAMLFactory.builder()
                .loaderOptions(loaderOptions)
                .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
                .build();
        return new ObjectMapper(factory);
    }

    /**
     * Build a fail-closed {@link AeroConfig} when {@code config.yml} fails to parse or exceeds
     * bounds. Never invokes unbounded platform YAML loaders. Preserves an already-enabled API
     * whitelist on reload, otherwise enforces {@link AeroConfig.ApiWhitelistConfig#failClosed()},
     * and overlays {@code aero.ae} identity if readable.
     */
    public static AeroConfig loadFailClosedFallback(
            Path dataDirectory,
            AeroConfig previous,
            boolean isReload
    ) {
        AeroConfig.ApiWhitelistConfig whitelist = (isReload && previous != null && previous.apiWhitelist().enabled())
                ? previous.apiWhitelist()
                : AeroConfig.ApiWhitelistConfig.failClosed();
        ReadinessGateConfig readiness = (isReload && previous != null)
                ? previous.readinessGate()
                : ReadinessGateConfig.defaults();
        AeroConfig base = new AeroConfig(
                "",
                "",
                "",
                false,
                AeroConfig.ControlConfig.disabled(),
                whitelist,
                AeroConfig.JoinQueueConfig.defaults(),
                AeroConfig.ShutdownMessagesConfig.defaults(),
                readiness);
        if (dataDirectory != null) {
            AeroIdentity primary = tryLoadIdentity(AeroIdentity.pathIn(dataDirectory));
            AeroIdentity sidecar = tryLoadIdentity(AeroIdentity.sidecarPathIn(dataDirectory));
            AeroConfig merged = applyIdentities(base, primary, sidecar, null, isReload && previous != null);
            return merged;
        }
        return base;
    }

    private static AeroIdentity tryLoadIdentity(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return null;
        }
        try {
            return AeroIdentity.load(path);
        } catch (Exception ignored) {
            return null;
        }
    }

    static IOException sanitizedYamlParseException(String fileName, JsonProcessingException e) {
        JsonLocation loc = e == null ? null : e.getLocation();
        if (loc != null && loc.getLineNr() > 0) {
            return new IOException("Invalid YAML syntax in " + fileName
                    + " at line " + loc.getLineNr()
                    + (loc.getColumnNr() > 0 ? ", column " + loc.getColumnNr() : ""));
        }
        return new IOException("Invalid YAML syntax in " + fileName);
    }

    /**
     * Migrate operator config if needed, then merge {@code config.yml} + {@code aero.ae}.
     */
    public static AeroConfig loadDataDirectory(
            Path dataDirectory,
            ClassLoader classLoader,
            Consumer<String> logInfo
    ) throws IOException {
        ConfigMigrator.ensureOperatorConfig(dataDirectory, classLoader, "config.yml", logInfo);
        return loadMerged(dataDirectory);
    }

    /**
     * Load without migration (tests / already-prepared dirs).
     */
    public static AeroConfig loadMerged(Path dataDirectory) throws IOException {
        Path configPath = dataDirectory.resolve("config.yml");
        Path identityPath = AeroIdentity.pathIn(dataDirectory);
        Path sidecarPath = AeroIdentity.sidecarPathIn(dataDirectory);

        Map<String, Object> yamlRoot = null;
        AeroConfig fromYaml = AeroConfig.empty();
        if (Files.isRegularFile(configPath)) {
            yamlRoot = loadYamlMap(configPath);
            fromYaml = AeroConfig.fromMap(yamlRoot);
        }
        Map<String, Object> localReadinessRaw = ReadinessGateConfig.extractRawSection(yamlRoot);

        AeroIdentity primary = Files.isRegularFile(identityPath) ? AeroIdentity.load(identityPath) : null;
        AeroIdentity sidecar = Files.isRegularFile(sidecarPath) ? AeroIdentity.load(sidecarPath) : null;
        if (primary == null && sidecar == null) {
            return fromYaml;
        }
        return applyIdentities(fromYaml, primary, sidecar, localReadinessRaw, false);
    }

    private static AeroConfig applyIdentities(
            AeroConfig base,
            AeroIdentity primary,
            AeroIdentity sidecar,
            Map<String, Object> localReadinessRaw,
            boolean preserveBaseReadiness
    ) {
        AeroConfig result = base;
        if (primary != null) {
            result = primary.applyOnto(result);
        } else if (sidecar != null && sidecar.hasAnyIdentityFields()) {
            result = sidecar.applyOnto(result);
        }
        if (preserveBaseReadiness) {
            return result.withReadinessGate(base.readinessGate());
        }
        Map<String, Object> sidecarReadiness = ReadinessGateConfig.mergeMaps(
                primary == null ? null : primary.readinessGate(),
                sidecar == null ? null : sidecar.readinessGate());
        Map<String, Object> effectiveReadinessMap = ReadinessGateConfig.mergeMaps(sidecarReadiness, localReadinessRaw);
        if (!effectiveReadinessMap.isEmpty()) {
            result = result.withReadinessGate(ReadinessGateConfig.fromMap(effectiveReadinessMap));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    public static AeroConfig loadYaml(Path path) throws IOException {
        return AeroConfig.fromMap(loadYamlMap(path));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> loadYamlMap(Path path) throws IOException {
        long size = Files.size(path);
        if (size > MAX_CONFIG_FILE_BYTES) {
            throw new IOException("config.yml exceeds maximum allowed size (" + MAX_CONFIG_FILE_BYTES + " bytes)");
        }
        try (InputStream in = Files.newInputStream(path)) {
            return YAML.readValue(in, Map.class);
        } catch (JsonProcessingException e) {
            throw sanitizedYamlParseException("config.yml", e);
        }
    }

    /**
     * Parse a small YAML file into a map, with the same limits as {@code config.yml}.
     *
     * @return the values, empty for an empty file
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseYamlMap(byte[] yaml, String fileName) throws IOException {
        if (yaml.length > MAX_CONFIG_FILE_BYTES) {
            throw new IOException(fileName + " exceeds maximum allowed size (" + MAX_CONFIG_FILE_BYTES + " bytes)");
        }
        try {
            JsonNode root = YAML.readTree(yaml);
            if (root == null || root.isMissingNode() || root.isNull()) {
                return new LinkedHashMap<String, Object>();
            }
            if (!root.isObject()) {
                throw new IOException(fileName + " must contain settings, not a single value or list");
            }
            return YAML.convertValue(root, LinkedHashMap.class);
        } catch (JsonProcessingException e) {
            throw sanitizedYamlParseException(fileName, e);
        }
    }

    @SuppressWarnings("unchecked")
    public static AeroConfig loadYamlResource(ClassLoader loader, String resourceName) throws IOException {
        try (InputStream in = loader.getResourceAsStream(resourceName)) {
            if (in == null) {
                throw new IOException("Missing resource: " + resourceName);
            }
            Map<String, Object> root = YAML.readValue(in, Map.class);
            return AeroConfig.fromMap(root);
        } catch (JsonProcessingException e) {
            throw sanitizedYamlParseException(resourceName, e);
        }
    }
}
