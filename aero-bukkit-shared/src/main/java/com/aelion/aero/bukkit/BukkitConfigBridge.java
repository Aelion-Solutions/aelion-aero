package com.aelion.aero.bukkit;

import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.config.AeroIdentity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Maps Bukkit {@code config.yml} (+ optional {@code aero.ae}) into {@link AeroConfig}.
 */
public final class BukkitConfigBridge {

    private BukkitConfigBridge() {
    }

    public static AeroConfig fromBukkit(FileConfiguration config) {
        return AeroConfig.fromMap(toMap(config));
    }

    /**
     * Fallback when primary loader fails: YAML + identity file if present.
     */
    public static AeroConfig fromBukkitMerged(Path dataDirectory, FileConfiguration config) {
        AeroConfig fromYaml = fromBukkit(config);
        Path identityPath = AeroIdentity.pathIn(dataDirectory);
        if (!Files.isRegularFile(identityPath)) {
            return fromYaml;
        }
        try {
            return AeroIdentity.load(identityPath).applyOnto(fromYaml);
        } catch (Exception e) {
            return fromYaml;
        }
    }

    private static Map<String, Object> toMap(FileConfiguration config) {
        Map<String, Object> root = new HashMap<>();
        root.put("panel-url", config.getString("panel-url", ""));
        root.put("server-id", config.getString("server-id", ""));
        root.put("token", config.getString("token", ""));
        root.put("panel-insecure-ssl", config.getBoolean("panel-insecure-ssl", false));
        ConfigurationSection control = config.getConfigurationSection("control");
        Map<String, Object> controlMap = new HashMap<>();
        if (control != null) {
            controlMap.put("enabled", control.getBoolean("enabled", false));
            controlMap.put("bind", control.getString("bind", "127.0.0.1"));
            controlMap.put("port", control.getInt("port", 25580));
            controlMap.put("token", control.getString("token", ""));
        }
        root.put("control", controlMap);
        ConfigurationSection api = config.getConfigurationSection("api");
        if (api != null) {
            ConfigurationSection whitelist = api.getConfigurationSection("whitelist");
            if (whitelist != null) {
                Map<String, Object> wlMap = new HashMap<>();
                wlMap.put("enabled", whitelist.getBoolean("enabled", false));
                wlMap.put("mode", whitelist.getString("mode", "enforce"));
                wlMap.put("allow-read-without-whitelist",
                        whitelist.getBoolean("allow-read-without-whitelist", false));
                wlMap.put("allowed-plugins", whitelist.getStringList("allowed-plugins"));
                wlMap.put("allowed-packages", whitelist.getStringList("allowed-packages"));
                Map<String, Object> apiMap = new HashMap<>();
                apiMap.put("whitelist", wlMap);
                root.put("api", apiMap);
            }
        }
        ConfigurationSection shutdownMessages = config.getConfigurationSection("shutdown-messages");
        if (shutdownMessages != null) {
            Map<String, Object> smMap = new HashMap<>();
            for (String key : shutdownMessages.getKeys(false)) {
                smMap.put(key, shutdownMessages.get(key));
            }
            root.put("shutdown-messages", smMap);
        }
        ConfigurationSection readinessGate = config.getConfigurationSection("readiness-gate");
        if (readinessGate == null) {
            readinessGate = config.getConfigurationSection("readinessGate");
        }
        if (readinessGate != null) {
            Map<String, Object> rgMap = new HashMap<>();
            for (String key : readinessGate.getKeys(false)) {
                rgMap.put(key, readinessGate.get(key));
            }
            root.put("readiness-gate", rgMap);
        }
        return root;
    }
}
