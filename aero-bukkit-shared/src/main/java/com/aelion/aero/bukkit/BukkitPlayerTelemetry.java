package com.aelion.aero.bukkit;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.bukkit.entity.Player;

/**
 * Reflection-safe live player ping and protocol version readers spanning Bukkit 1.8 through Paper 26.
 */
final class BukkitPlayerTelemetry {

    private static final Method PLAYER_GET_PING = findPlayerMethod("getPing");
    private static final Method PLAYER_GET_PROTOCOL = findPlayerMethod("getProtocolVersion");

    private BukkitPlayerTelemetry() {
    }

    /**
     * Read live player ping in milliseconds, or {@code -1L} when unavailable (e.g. legacy 1.8 without handle).
     */
    static long readPing(Player player) {
        if (player == null) {
            return -1L;
        }
        if (PLAYER_GET_PING != null) {
            try {
                Object val = PLAYER_GET_PING.invoke(player);
                if (val instanceof Number) {
                    return ((Number) val).longValue();
                }
            } catch (Throwable ignored) {
                // fall through
            }
        }
        // Fallback for concrete CraftPlayer or legacy 1.8-1.16 EntityPlayer.ping
        try {
            Method concretePing = player.getClass().getMethod("getPing");
            Object val = concretePing.invoke(player);
            if (val instanceof Number) {
                return ((Number) val).longValue();
            }
        } catch (Throwable ignored) {
            // fall through
        }
        try {
            Method getHandle = player.getClass().getMethod("getHandle");
            Object handle = getHandle.invoke(player);
            if (handle != null) {
                Field pingField = findField(handle.getClass(), "ping");
                if (pingField != null) {
                    pingField.setAccessible(true);
                    Object val = pingField.get(handle);
                    if (val instanceof Number) {
                        return ((Number) val).longValue();
                    }
                }
            }
        } catch (Throwable ignored) {
            // unavailable
        }
        return -1L;
    }

    /**
     * Read player protocol version (Paper 1.19+ {@code Player#getProtocolVersion()}), or {@code -1} if unavailable.
     */
    static int readProtocolVersion(Player player) {
        if (player == null) {
            return -1;
        }
        if (PLAYER_GET_PROTOCOL != null) {
            try {
                Object val = PLAYER_GET_PROTOCOL.invoke(player);
                if (val instanceof Number) {
                    return ((Number) val).intValue();
                }
            } catch (Throwable ignored) {
                // fall through
            }
        }
        try {
            Method concreteProtocol = player.getClass().getMethod("getProtocolVersion");
            Object val = concreteProtocol.invoke(player);
            if (val instanceof Number) {
                return ((Number) val).intValue();
            }
        } catch (Throwable ignored) {
            // unavailable
        }
        return -1;
    }

    private static Method findPlayerMethod(String name) {
        try {
            return Player.class.getMethod(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> cls, String name) {
        Class<?> current = cls;
        while (current != null && current != Object.class) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }
}
