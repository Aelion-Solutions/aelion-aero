package com.aelion.aero.common.control;

import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.json.AeroJson;
import com.aelion.aero.common.util.Strings;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared security and lifecycle helpers for loopback HTTP control servers across all platforms.
 */
public final class ControlHttpUtil {

    /** Maximum accepted HTTP request body size (1 MiB). */
    public static final int MAX_BODY_BYTES = 1024 * 1024;
    /** Recommended minimum control token length (warns if shorter). */
    public static final int MIN_RECOMMENDED_TOKEN_LENGTH = 16;

    private static final int CORE_THREADS = 2;
    private static final int MAX_THREADS = 8;
    private static final int QUEUE_CAPACITY = 64;
    private static final long KEEP_ALIVE_SECONDS = 60L;

    private ControlHttpUtil() {
    }

    /**
     * Configure conservative JDK {@code com.sun.net.httpserver} request/response deadlines
     * if the JVM operator has not explicitly set them, defending against slowloris stalls.
     */
    public static void configureServerTimeouts() {
        setPropertyIfAbsent("sun.net.httpserver.maxReqTime", "10");
        setPropertyIfAbsent("sun.net.httpserver.maxRspTime", "10");
        setPropertyIfAbsent("sun.net.httpserver.maxReqHeaders", "64");
        setPropertyIfAbsent("sun.net.httpserver.maxIdleConnections", "16");
        setPropertyIfAbsent("sun.net.httpserver.idleInterval", "10");
    }

    private static void setPropertyIfAbsent(String key, String value) {
        try {
            if (System.getProperty(key) == null) {
                System.setProperty(key, value);
            }
        } catch (SecurityException ignored) {
            // Best-effort under restricted environments
        }
    }

    /**
     * Validate control server configuration and resolve a guaranteed loopback bind address
     * BEFORE stopping any previously active listener.
     */
    public static InetSocketAddress resolveLoopbackBindAddress(AeroConfig.ControlConfig control) throws IOException {
        if (control == null) {
            throw new IOException("control config is required");
        }
        if (!control.isLoopbackBind()) {
            throw new IOException("control.bind must be loopback (127.0.0.1 / ::1), got: " + control.bind());
        }
        if (control.token().isEmpty()) {
            throw new IOException("control.token is required when control.enabled=true");
        }
        InetSocketAddress address = new InetSocketAddress(control.bind(), control.port());
        InetAddress resolved = address.getAddress();
        if (address.isUnresolved() || resolved == null || !resolved.isLoopbackAddress()) {
            throw new IOException("control.bind resolved to non-loopback address: " + control.bind());
        }
        return address;
    }

    /**
     * Validate the HTTP {@code Host} header against loopback literals (defense-in-depth against
     * DNS rebinding). When {@code boundPort > 0} and the header includes a port, the port must
     * match {@code boundPort}.
     */
    public static boolean isValidLoopbackHostHeader(String hostHeader, int boundPort) {
        if (Strings.isBlank(hostHeader)) {
            return false;
        }
        String trimmed = hostHeader.trim().toLowerCase(Locale.ROOT);
        String host;
        String portStr = null;
        if (trimmed.startsWith("[")) {
            int close = trimmed.indexOf(']');
            if (close < 0) {
                return false;
            }
            host = trimmed.substring(0, close + 1);
            String rest = trimmed.substring(close + 1);
            if (!rest.isEmpty()) {
                if (!rest.startsWith(":")) {
                    return false;
                }
                portStr = rest.substring(1);
            }
        } else {
            int colon = trimmed.indexOf(':');
            if (colon >= 0) {
                // Reject multiple colons (unbracketed IPv6 or malformed host:port)
                if (trimmed.indexOf(':', colon + 1) >= 0) {
                    return false;
                }
                host = trimmed.substring(0, colon);
                portStr = trimmed.substring(colon + 1);
            } else {
                host = trimmed;
            }
        }
        boolean loopbackHost = "127.0.0.1".equals(host)
                || "localhost".equals(host)
                || "[::1]".equals(host);
        if (!loopbackHost) {
            return false;
        }
        if (portStr != null) {
            if (portStr.isEmpty()) {
                return false;
            }
            try {
                int parsedPort = Integer.parseInt(portStr);
                if (parsedPort <= 0 || parsedPort > 65535) {
                    return false;
                }
                if (boundPort > 0 && parsedPort != boundPort) {
                    return false;
                }
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns {@code true} when a browser {@code Origin} header is present (loopback daemon
     * requests never originate from a web browser; rejecting Origin blocks CSRF/DNS-rebinding).
     */
    public static boolean hasOriginHeader(String originHeader) {
        return Strings.isNotBlank(originHeader);
    }

    /**
     * Exact URI path matching so JDK {@code HttpServer} prefix contexts do not accept subpaths
     * like {@code /v1/health/extra}.
     */
    public static boolean matchesExactPath(String requestPath, String expectedPath) {
        return expectedPath != null && expectedPath.equals(requestPath);
    }

    /**
     * Bounded daemon executor for loopback control HTTP handling. Callers must call
     * {@link ExecutorService#shutdownNow()} when stopping the server.
     */
    public static ExecutorService newControlExecutor() {
        final AtomicInteger ids = new AtomicInteger(1);
        ThreadFactory factory = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "aero-control-" + ids.getAndIncrement());
                t.setDaemon(true);
                return t;
            }
        };
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                CORE_THREADS,
                MAX_THREADS,
                KEEP_ALIVE_SECONDS,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(QUEUE_CAPACITY),
                factory,
                new ThreadPoolExecutor.AbortPolicy()
        );
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /**
     * Constant-time UTF-8 token comparison using {@link MessageDigest#isEqual(byte[], byte[])}.
     */
    public static boolean constantTimeEquals(String provided, String expected) {
        if (provided == null || expected == null) {
            return false;
        }
        byte[] a = provided.getBytes(StandardCharsets.UTF_8);
        byte[] b = expected.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }

    /**
     * Pre-check declared {@code Content-Length} header before reading stream bytes.
     * Throws {@link PayloadTooLargeException} if declared length exceeds {@code maxBytes},
     * or {@link IllegalArgumentException} if malformed/negative.
     */
    public static void checkContentLength(String contentLengthHeader, int maxBytes) throws IOException {
        if (Strings.isBlank(contentLengthHeader)) {
            return;
        }
        long declared;
        try {
            declared = Long.parseLong(contentLengthHeader.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid Content-Length header");
        }
        if (declared < 0L) {
            throw new IllegalArgumentException("negative Content-Length header");
        }
        if (declared > Math.max(0, maxBytes)) {
            throw new PayloadTooLargeException("Content-Length exceeds " + maxBytes + " bytes");
        }
    }

    /**
     * Read at most {@link #MAX_BODY_BYTES} from {@code in} after checking {@code Content-Length}.
     */
    public static byte[] readBodyBounded(InputStream in, String contentLengthHeader) throws IOException {
        checkContentLength(contentLengthHeader, MAX_BODY_BYTES);
        return readBodyBounded(in, MAX_BODY_BYTES);
    }

    /**
     * Read at most {@link #MAX_BODY_BYTES} from {@code in}; throws {@link PayloadTooLargeException}
     * if the stream exceeds the cap.
     */
    public static byte[] readBodyBounded(InputStream in) throws IOException {
        return readBodyBounded(in, MAX_BODY_BYTES);
    }

    public static byte[] readBodyBounded(InputStream in, int maxBytes) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        int limit = Math.max(0, maxBytes);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > limit) {
                throw new PayloadTooLargeException("request body exceeds " + limit + " bytes");
            }
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

    /**
     * Safely serialize {@code {"error": message}} through Jackson.
     */
    public static String errorJson(String message) {
        String safe = message == null ? "error" : message;
        try {
            return AeroJson.mapper().writeValueAsString(Collections.singletonMap("error", safe));
        } catch (JsonProcessingException e) {
            return "{\"error\":\"internal serialization error\"}";
        }
    }

    /**
     * Thrown when a control request body exceeds {@link #MAX_BODY_BYTES}.
     */
    public static final class PayloadTooLargeException extends IOException {
        private static final long serialVersionUID = 1L;

        public PayloadTooLargeException(String message) {
            super(message);
        }
    }
}
