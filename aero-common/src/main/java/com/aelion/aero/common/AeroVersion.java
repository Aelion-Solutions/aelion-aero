package com.aelion.aero.common;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Plugin version reported to operators and control health checks.
 * Keep in sync with {@code gradle.properties} until build-time injection exists.
 */
public final class AeroVersion {

    public static final String VERSION = "0.6.4"; // x-release-please-version

    private static final String RUNNING = readRunning();

    private AeroVersion() {
    }

    /** Version this JAR was built as. Unlike {@link #VERSION}, releases always get the right one. */
    public static String running() {
        return RUNNING;
    }

    private static String readRunning() {
        try (InputStream in = AeroVersion.class.getResourceAsStream("version.properties")) {
            if (in != null) {
                Properties properties = new Properties();
                properties.load(in);
                String version = properties.getProperty("version", "").trim();
                if (!version.isEmpty()) {
                    return version;
                }
            }
        } catch (IOException ignored) {
            // Fall back to the constant.
        }
        return VERSION;
    }
}
