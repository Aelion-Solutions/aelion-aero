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
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Logger;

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
    private static final int OVERLOAD_QUEUE_CAPACITY = 32;
    private static final long KEEP_ALIVE_SECONDS = 60L;
    private static final long REJECT_LOG_COOLDOWN_MS = 5_000L;
    private static final Logger FALLBACK_LOGGER = Logger.getLogger(ControlHttpUtil.class.getName());
    private static final ThreadLocal<Boolean> OVERLOAD_REJECTED = new ThreadLocal<Boolean>();

    private ControlHttpUtil() {
    }

    /**
     * Returns {@code true} on the current thread when the control executor rejected a saturated
     * request and routed it to the fast-fail 503 overload responder.
     */
    public static boolean isOverloadRejected() {
        return Boolean.TRUE.equals(OVERLOAD_REJECTED.get());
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

    private static final int MAX_BACKEND_HOST_LENGTH = 253;

    /**
     * Parse a backend {@code host:port} or {@code [ipv6]:port} address WITHOUT performing any
     * blocking OS DNS lookup on the calling thread:
     * <ul>
     *   <li>IPv4 numeric literals are parsed directly into a resolved {@link InetSocketAddress}
     *       via {@link InetAddress#getByAddress(String, byte[])} (zero DNS).</li>
     *   <li>Bracketed IPv6 numeric literals are parsed strictly in-memory (zero DNS).</li>
     *   <li>Valid RFC-1123 hostnames return {@link InetSocketAddress#createUnresolved(String, int)}
     *       so Netty resolves them asynchronously on connect without stalling control workers.</li>
     * </ul>
     */
    public static InetSocketAddress parseBackendAddress(String address) {
        if (Strings.isBlank(address)) {
            return null;
        }
        String trimmed = address.trim();
        int colon = trimmed.lastIndexOf(':');
        if (colon <= 0 || colon == trimmed.length() - 1) {
            return null;
        }
        int port;
        try {
            port = Integer.parseInt(trimmed.substring(colon + 1));
        } catch (NumberFormatException e) {
            return null;
        }
        if (port <= 0 || port > 65535) {
            return null;
        }
        String host = trimmed.substring(0, colon);
        if (host.isEmpty() || host.length() > MAX_BACKEND_HOST_LENGTH + 2) {
            return null;
        }
        // Bracketed IPv6 numeric literal: [::1], [fe80::1], [::ffff:127.0.0.1]
        if (host.startsWith("[") && host.endsWith("]")) {
            String inner = host.substring(1, host.length() - 1);
            if (!isStrictIpv6LiteralSyntax(inner)) {
                return null;
            }
            try {
                InetAddress addr = InetAddress.getByName(inner);
                if (addr == null || addr.getAddress().length != 16) {
                    return null;
                }
                return new InetSocketAddress(addr, port);
            } catch (UnknownHostException e) {
                return null;
            }
        }
        if (host.length() > MAX_BACKEND_HOST_LENGTH) {
            return null;
        }
        // IPv4 numeric literal: resolved in-memory with zero DNS.
        byte[] ipv4 = tryParseIpv4Literal(host);
        if (ipv4 != null) {
            try {
                return new InetSocketAddress(InetAddress.getByAddress(host, ipv4), port);
            } catch (UnknownHostException e) {
                return null;
            }
        }
        // Strict RFC-1123 hostname (non-numeric) -> unresolved socket address (zero blocking DNS).
        if (!isValidRfc1123Hostname(host)) {
            return null;
        }
        return InetSocketAddress.createUnresolved(host, port);
    }

    private static boolean isStrictIpv6LiteralSyntax(String inner) {
        if (inner == null || inner.isEmpty() || inner.length() > 45 || inner.indexOf(':') < 0) {
            return false;
        }
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            boolean ok = (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F')
                    || c == ':'
                    || c == '.';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static byte[] tryParseIpv4Literal(String host) {
        int len = host.length();
        if (len < 7 || len > 15) {
            return null;
        }
        byte[] out = new byte[4];
        int part = 0;
        int val = 0;
        int digits = 0;
        for (int i = 0; i < len; i++) {
            char c = host.charAt(i);
            if (c == '.') {
                if (digits == 0 || part >= 3) {
                    return null;
                }
                out[part++] = (byte) val;
                val = 0;
                digits = 0;
            } else if (c >= '0' && c <= '9') {
                if (digits > 0 && val == 0) {
                    return null; // Reject ambiguous leading zeros (octal)
                }
                val = val * 10 + (c - '0');
                if (val > 255) {
                    return null;
                }
                digits++;
            } else {
                return null;
            }
        }
        if (digits == 0 || part != 3) {
            return null;
        }
        out[3] = (byte) val;
        return out;
    }

    private static boolean isValidRfc1123Hostname(String host) {
        if (host == null || host.isEmpty() || host.length() > MAX_BACKEND_HOST_LENGTH) {
            return false;
        }
        if (host.startsWith(".") || host.endsWith(".")) {
            return false;
        }
        int labelLen = 0;
        boolean allNumericHost = true;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c == '.') {
                if (labelLen == 0 || host.charAt(i - 1) == '-') {
                    return false;
                }
                labelLen = 0;
                continue;
            }
            boolean isDigit = c >= '0' && c <= '9';
            boolean isAlpha = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
            if (!isDigit && !isAlpha && c != '-') {
                return false;
            }
            if (labelLen == 0 && c == '-') {
                return false;
            }
            labelLen++;
            if (labelLen > 63) {
                return false;
            }
            if (!isDigit) {
                allNumericHost = false;
            }
        }
        if (labelLen == 0 || host.charAt(host.length() - 1) == '-') {
            return false;
        }
        // Reject invalid numeric dotted quads like 999.999.999.999 or bare numeric hostnames.
        return !allNumericHost;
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
     * Validate HTTP {@code Host} headers strictly: requires exactly one {@code Host} header
     * matching loopback literals (and {@code boundPort} when specified). Rejects missing or
     * duplicate {@code Host} headers per RFC 9112 section 3.2.
     */
    public static boolean isValidSingleLoopbackHostHeader(List<String> hostHeaders, int boundPort) {
        if (hostHeaders == null || hostHeaders.size() != 1) {
            return false;
        }
        return isValidLoopbackHostHeader(hostHeaders.get(0), boundPort);
    }

    /**
     * Returns {@code true} when a browser {@code Origin} header is present (loopback daemon
     * requests never originate from a web browser; rejecting Origin blocks CSRF/DNS-rebinding).
     */
    public static boolean hasOriginHeader(String originHeader) {
        return Strings.isNotBlank(originHeader);
    }

    /**
     * Returns {@code true} when ANY {@code Origin} header is present in the request (even blank
     * or duplicated), preventing multi-header bypasses such as
     * {@code Origin: \r\nOrigin: https://evil.example}.
     */
    public static boolean hasAnyOriginHeader(List<String> originHeaders) {
        return originHeaders != null && !originHeaders.isEmpty();
    }

    /**
     * Exact URI path matching so JDK {@code HttpServer} prefix contexts do not accept subpaths
     * like {@code /v1/health/extra}.
     */
    public static boolean matchesExactPath(String requestPath, String expectedPath) {
        return expectedPath != null && expectedPath.equals(requestPath);
    }

    /**
     * Bounded daemon executor for loopback control HTTP handling. Uses a non-throwing saturation
     * handler (never throwing {@code RejectedExecutionException} into the JDK {@code HttpServer}
     * NIO dispatcher) and fast-fails saturated HTTP exchanges with HTTP 503 via a bounded
     * overload responder. Callers must call {@link ExecutorService#shutdownNow()} on stop.
     */
    public static ExecutorService newControlExecutor() {
        return newControlExecutor(null);
    }

    public static ExecutorService newControlExecutor(final Consumer<String> warnLogger) {
        final AtomicInteger ids = new AtomicInteger(1);
        final AtomicInteger overloadIds = new AtomicInteger(1);
        final AtomicLong lastRejectLogMs = new AtomicLong(0L);
        ThreadFactory factory = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "aero-control-" + ids.getAndIncrement());
                t.setDaemon(true);
                return t;
            }
        };
        ThreadFactory overloadFactory = new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "aero-control-overload-" + overloadIds.getAndIncrement());
                t.setDaemon(true);
                return t;
            }
        };
        final ThreadPoolExecutor overloadResponder = new ThreadPoolExecutor(
                1,
                1,
                KEEP_ALIVE_SECONDS,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(OVERLOAD_QUEUE_CAPACITY),
                overloadFactory,
                new ThreadPoolExecutor.DiscardPolicy()
        );
        overloadResponder.allowCoreThreadTimeOut(true);

        RejectedExecutionHandler saturationHandler = new RejectedExecutionHandler() {
            @Override
            public void rejectedExecution(final Runnable r, ThreadPoolExecutor executor) {
                if (executor.isShutdown()) {
                    return;
                }
                long now = System.currentTimeMillis();
                long prev = lastRejectLogMs.get();
                if (now - prev >= REJECT_LOG_COOLDOWN_MS && lastRejectLogMs.compareAndSet(prev, now)) {
                    String msg = "Control HTTP executor saturated (maxThreads=" + MAX_THREADS
                            + ", queue=" + QUEUE_CAPACITY + "); rejecting overflow request with HTTP 503";
                    if (warnLogger != null) {
                        warnLogger.accept(msg);
                    } else {
                        FALLBACK_LOGGER.warning(msg);
                    }
                }
                // For JDK HttpServer exchange tasks, route to the bounded overload responder so
                // our HttpHandler returns HTTP 503 Service Unavailable and closes the connection
                // cleanly without throwing RejectedExecutionException into the NIO dispatcher.
                if (r != null && r.getClass().getName().startsWith("sun.net.httpserver.")
                        && !overloadResponder.isShutdown()) {
                    overloadResponder.execute(new Runnable() {
                        @Override
                        public void run() {
                            OVERLOAD_REJECTED.set(Boolean.TRUE);
                            try {
                                r.run();
                            } finally {
                                OVERLOAD_REJECTED.remove();
                            }
                        }
                    });
                }
            }
        };

        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                CORE_THREADS,
                MAX_THREADS,
                KEEP_ALIVE_SECONDS,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(QUEUE_CAPACITY),
                factory,
                saturationHandler
        ) {
            @Override
            public void shutdown() {
                overloadResponder.shutdown();
                super.shutdown();
            }

            @Override
            public List<Runnable> shutdownNow() {
                overloadResponder.shutdownNow();
                return super.shutdownNow();
            }
        };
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
