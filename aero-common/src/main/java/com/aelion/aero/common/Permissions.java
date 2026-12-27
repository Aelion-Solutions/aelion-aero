package com.aelion.aero.common;

import java.util.function.Predicate;

/**
 * Bukkit / Velocity permission nodes and shared allow checks.
 *
 * <p>{@code admin} implies {@code info}, {@code send}, {@code drain}, and {@code broadcast}.
 * {@code create}, {@code send}, {@code drain}, and {@code broadcast} each imply {@code info} in
 * code (Velocity has no YAML children). They do not imply each other.
 */
public final class Permissions {

    public static final String INFO = "aelion.aero.info";
    public static final String ADMIN = "aelion.aero.admin";
    /** Create servers/groups via panel (`/ae create-*`, proxy only). */
    public static final String CREATE = "aelion.aero.create";
    /** Mass-transfer players (`/ae send`, `/aes send`). */
    public static final String SEND = "aelion.aero.send";
    /** Graceful drain & maintenance toggles (`/ae drain`, `/ae maintenance`). */
    public static final String DRAIN = "aelion.aero.drain";
    /** Broadcast chat/title/actionbar messages (`/ae broadcast`, `/aes broadcast`). */
    public static final String BROADCAST = "aelion.aero.broadcast";
    /** Bypass proxy-side draining / maintenance server-connect guards. */
    public static final String MAINTENANCE_BYPASS = "aelion.aero.maintenance.bypass";

    private Permissions() {
    }

    /** Read / help / info / status / ping / servers / backends / notify. */
    public static boolean allowsInfo(Predicate<String> hasPermission) {
        return hasPermission.test(INFO)
                || hasPermission.test(ADMIN)
                || hasPermission.test(CREATE)
                || hasPermission.test(SEND)
                || hasPermission.test(DRAIN)
                || hasPermission.test(BROADCAST);
    }

    /** Reload / kick / transfer. */
    public static boolean allowsAdmin(Predicate<String> hasPermission) {
        return hasPermission.test(ADMIN);
    }

    /** Proxy create-server (does not imply admin). */
    public static boolean allowsCreate(Predicate<String> hasPermission) {
        return hasPermission.test(CREATE);
    }

    /** Mass player transfers (`send`). Implied by `admin`. */
    public static boolean allowsSend(Predicate<String> hasPermission) {
        return hasPermission.test(SEND) || hasPermission.test(ADMIN);
    }

    /** Drain & maintenance actions (`drain`, `maintenance`). Implied by `admin`. */
    public static boolean allowsDrain(Predicate<String> hasPermission) {
        return hasPermission.test(DRAIN) || hasPermission.test(ADMIN);
    }

    /** Broadcast announcements (`broadcast`). Implied by `admin`. */
    public static boolean allowsBroadcast(Predicate<String> hasPermission) {
        return hasPermission.test(BROADCAST) || hasPermission.test(ADMIN);
    }

    /** Bypass proxy maintenance/drain routing blocks. Implied by `admin`. */
    public static boolean allowsMaintenanceBypass(Predicate<String> hasPermission) {
        return hasPermission.test(MAINTENANCE_BYPASS) || hasPermission.test(ADMIN);
    }

    /** Outer command gate: any Aero node. */
    public static boolean allowsAny(Predicate<String> hasPermission) {
        return hasPermission.test(INFO)
                || hasPermission.test(ADMIN)
                || hasPermission.test(CREATE)
                || hasPermission.test(SEND)
                || hasPermission.test(DRAIN)
                || hasPermission.test(BROADCAST);
    }
}
