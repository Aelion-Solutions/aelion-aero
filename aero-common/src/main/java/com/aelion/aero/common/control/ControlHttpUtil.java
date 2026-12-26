package com.aelion.aero.common.control;

import com.aelion.aero.common.json.AeroJson;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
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

    private static final int CORE_THREADS = 2;
    private static final int MAX_THREADS = 8;
    private static final int QUEUE_CAPACITY = 64;
    private static final long KEEP_ALIVE_SECONDS = 60L;

    private ControlHttpUtil() {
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
