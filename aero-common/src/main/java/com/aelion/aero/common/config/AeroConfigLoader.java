package com.aelion.aero.common.config;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Consumer;
import org.yaml.snakeyaml.LoaderOptions;

/**
 * Loads {@link AeroConfig} from operator {@code config.yml} + identity {@code aero.ae}.
 */
public final class AeroConfigLoader {

    static final long MAX_CONFIG_FILE_BYTES = 256L * 1024L;
    private static final ObjectMapper YAML = createBoundedYamlMapper();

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
        AeroConfig base = new AeroConfig(
                "",
                "",
                "",
                false,
                AeroConfig.ControlConfig.disabled(),
                whitelist,
                AeroConfig.JoinQueueConfig.defaults(),
                AeroConfig.ShutdownMessagesConfig.defaults());
        if (dataDirectory != null) {
            Path identityPath = AeroIdentity.pathIn(dataDirectory);
            if (Files.isRegularFile(identityPath)) {
                try {
                    AeroIdentity identity = AeroIdentity.load(identityPath);
                    return identity.applyOnto(base);
                } catch (Exception ignored) {
                    // Fall through to fail-closed base config without identity.
                }
            }
        }
        return base;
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

        AeroConfig fromYaml = AeroConfig.empty();
        if (Files.isRegularFile(configPath)) {
            fromYaml = loadYaml(configPath);
        }

        if (Files.isRegularFile(identityPath)) {
            AeroIdentity identity = AeroIdentity.load(identityPath);
            return identity.applyOnto(fromYaml);
        }
        // Legacy: identity still in config.yml
        return fromYaml;
    }

    @SuppressWarnings("unchecked")
    public static AeroConfig loadYaml(Path path) throws IOException {
        long size = Files.size(path);
        if (size > MAX_CONFIG_FILE_BYTES) {
            throw new IOException("config.yml exceeds maximum allowed size (" + MAX_CONFIG_FILE_BYTES + " bytes)");
        }
        try (InputStream in = Files.newInputStream(path)) {
            Map<String, Object> root = YAML.readValue(in, Map.class);
            return AeroConfig.fromMap(root);
        } catch (JsonProcessingException e) {
            throw sanitizedYamlParseException("config.yml", e);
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
