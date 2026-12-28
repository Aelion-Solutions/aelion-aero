package com.aelion.aero.common;

/**
 * Version this JAR was built as, filled in by the build.
 * A constant, because the Velocity {@code @Plugin} annotation needs one.
 */
public final class AeroVersion {

    public static final String VERSION = "${version}";

    private AeroVersion() {
    }
}
