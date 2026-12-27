package com.aelion.aero.common.api;

import com.aelion.aero.common.AeroVersion;
import com.aelion.aero.common.config.AeroConfig;
import com.aelion.aero.common.control.ControlHttpUtil;
import com.aelion.aero.common.json.AeroJson;
import com.aelion.aero.common.util.Strings;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * {@link PanelClient} using OkHttp and Bearer server token.
 */
public final class HttpPanelClient implements PanelClient {

    /** Maximum accepted Panel HTTP response body size (4 MiB). */
    public static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ETAG_LENGTH = 256;

    private static final Logger LOGGER = Logger.getLogger(HttpPanelClient.class.getName());
    private static final Set<String> WARNED_CLEARTEXT_URLS =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final int MAX_WARNED_URLS = 64;

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final TypeReference<List<ServerInfoResponse>> SERVER_LIST_TYPE =
            new TypeReference<List<ServerInfoResponse>>() {
            };
    private static final TypeReference<List<GroupInfoResponse>> GROUP_LIST_TYPE =
            new TypeReference<List<GroupInfoResponse>>() {
            };

    private final AeroConfig config;
    private final OkHttpClient httpClient;
    private final AtomicLong lastRttMillis;

    public HttpPanelClient(AeroConfig config) {
        this(config, null, null);
    }

    public HttpPanelClient(AeroConfig config, OkHttpClient httpClient) {
        this(config, httpClient, null);
    }

    HttpPanelClient(AeroConfig config, OkHttpClient httpClient, AtomicLong lastRttMillis) {
        this.config = config;
        this.httpClient = httpClient == null
                ? PanelHttp.newClient(config != null && config.panelInsecureSsl())
                : httpClient;
        this.lastRttMillis = lastRttMillis == null ? new AtomicLong(-1L) : lastRttMillis;
    }

    public long lastRttMillis() {
        return lastRttMillis.get();
    }

    OkHttpClient httpClient() {
        return httpClient;
    }

    @Override
    public PanelHealthResponse ping() {
        requireConfigured();
        return get(PanelPaths.HEALTH, PanelHealthResponse.class);
    }

    @Override
    public ServerInfoResponse getServerInfo() {
        requireConfigured();
        return get(PanelPaths.server(config.serverId()), ServerInfoResponse.class);
    }

    @Override
    public List<ServerInfoResponse> listServers() {
        requireConfigured();
        Request request = baseRequest(PanelPaths.SERVERS).get().build();
        return sendList(request, SERVER_LIST_TYPE);
    }

    @Override
    public List<GroupInfoResponse> listGroups() {
        requireConfigured();
        Request request = baseRequest(PanelPaths.GROUPS).get().build();
        return sendList(request, GROUP_LIST_TYPE);
    }

    @Override
    public ConditionalListResult<ServerInfoResponse> listServersConditional(String ifNoneMatch) {
        requireConfigured();
        Request.Builder builder = baseRequest(PanelPaths.SERVERS).get();
        String safeEtag = sanitizeEtag(ifNoneMatch);
        if (safeEtag != null) {
            builder.header("If-None-Match", safeEtag);
        }
        return sendConditionalList(builder.build(), SERVER_LIST_TYPE, safeEtag);
    }

    @Override
    public ConditionalListResult<GroupInfoResponse> listGroupsConditional(String ifNoneMatch) {
        requireConfigured();
        Request.Builder builder = baseRequest(PanelPaths.GROUPS).get();
        String safeEtag = sanitizeEtag(ifNoneMatch);
        if (safeEtag != null) {
            builder.header("If-None-Match", safeEtag);
        }
        return sendConditionalList(builder.build(), GROUP_LIST_TYPE, safeEtag);
    }

    @Override
    public CreateServerResponse createServer(CreateServerRequest request) {
        requireConfigured();
        return post(PanelPaths.SERVERS, request, CreateServerResponse.class);
    }

    @Override
    public CreateGroupResponse createGroup(CreateGroupRequest request) {
        requireConfigured();
        return post(PanelPaths.GROUPS, request, CreateGroupResponse.class);
    }

    @Override
    public void postSelfStatus(SelfStatusRequest request) {
        requireConfigured();
        post(PanelPaths.SELF_STATUS, request == null ? new SelfStatusRequest() : request, VoidResponse.class);
    }

    /** Marker for endpoints that return empty / ignored bodies. */
    public static final class VoidResponse {
    }

    private void requireConfigured() {
        if (!config.isPanelConfigured()) {
            throw new PanelNotConfiguredException();
        }
    }

    private <T> T get(String path, Class<T> type) {
        Request request = baseRequest(path).get().build();
        return send(request, type);
    }

    private <T> T post(String path, Object body, Class<T> type) {
        String json;
        try {
            json = AeroJson.mapper().writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new PanelApiException(0, "Failed to encode request: " + e.getMessage());
        }
        Request request = baseRequest(path)
                .post(RequestBody.create(json, JSON))
                .build();
        return send(request, type);
    }

    private Request.Builder baseRequest(String path) {
        String base = trimTrailingSlash(config.panelUrl());
        warnIfNonLoopbackCleartext(base);
        return new Request.Builder()
                .url(base + path)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + config.token())
                .header("User-Agent", "AelionAero/" + AeroVersion.VERSION);
    }

    static boolean isNonLoopbackHttpUrl(String rawUrl) {
        if (Strings.isBlank(rawUrl)) {
            return false;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            if (!"http".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            String host = uri.getHost();
            if (host == null) {
                return false;
            }
            String norm = host.toLowerCase(Locale.ROOT);
            if (norm.startsWith("[") && norm.endsWith("]")) {
                norm = norm.substring(1, norm.length() - 1);
            }
            return !("localhost".equals(norm) || "127.0.0.1".equals(norm) || "::1".equals(norm));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static void warnIfNonLoopbackCleartext(String baseUrl) {
        if (!isNonLoopbackHttpUrl(baseUrl)) {
            return;
        }
        if (WARNED_CLEARTEXT_URLS.size() < MAX_WARNED_URLS && WARNED_CLEARTEXT_URLS.add(baseUrl)) {
            LOGGER.warning("SECURITY WARNING: panel-url '" + Strings.sanitizeForLog(baseUrl, 128)
                    + "' uses cleartext HTTP over a non-loopback host; Bearer token is transmitted unencrypted. "
                    + "Use https:// in production.");
        }
    }

    private <T> T send(Request request, Class<T> type) {
        long startNanos = System.nanoTime();
        try (Response response = httpClient.newCall(request).execute()) {
            recordRtt(startNanos);
            int status = response.code();
            String body = readBody(response);
            if (status < 200 || status >= 300) {
                throw new PanelApiException(status, body);
            }
            if (Strings.isBlank(body)) {
                try {
                    return type.getDeclaredConstructor().newInstance();
                } catch (ReflectiveOperationException e) {
                    throw new PanelApiException(status, "Empty response body");
                }
            }
            return AeroJson.mapper().readValue(body, type);
        } catch (PanelApiException e) {
            throw e;
        } catch (IOException e) {
            throw new PanelApiException(0, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private <T> List<T> sendList(Request request, TypeReference<List<T>> type) {
        return sendConditionalList(request, type, null).items();
    }

    private <T> ConditionalListResult<T> sendConditionalList(
            Request request,
            TypeReference<List<T>> type,
            String previousEtag
    ) {
        long startNanos = System.nanoTime();
        try (Response response = httpClient.newCall(request).execute()) {
            recordRtt(startNanos);
            int status = response.code();
            String etag = sanitizeEtag(response.header("ETag"));
            if (status == 304) {
                return ConditionalListResult.notModified(etag != null ? etag : sanitizeEtag(previousEtag));
            }
            String body = readBody(response);
            if (status < 200 || status >= 300) {
                throw new PanelApiException(status, body);
            }
            if (Strings.isBlank(body)) {
                return ConditionalListResult.modified(Collections.<T>emptyList(), etag);
            }
            List<T> list = AeroJson.mapper().readValue(body, type);
            return ConditionalListResult.modified(list == null ? Collections.<T>emptyList() : list, etag);
        } catch (PanelApiException e) {
            throw e;
        } catch (IOException e) {
            throw new PanelApiException(0, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private void recordRtt(long startNanos) {
        long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        lastRttMillis.set(elapsedMs);
    }

    private static String readBody(Response response) throws IOException {
        ResponseBody body = response.body();
        if (body == null) {
            return "";
        }
        long declaredLen = body.contentLength();
        if (declaredLen > MAX_RESPONSE_BYTES) {
            throw new IOException("Panel response body exceeds " + MAX_RESPONSE_BYTES + " bytes");
        }
        byte[] bytes = ControlHttpUtil.readBodyBounded(body.byteStream(), MAX_RESPONSE_BYTES);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Validate an HTTP ETag header value so malformed/non-ASCII values can never cause
     * {@link Request.Builder#header(String, String)} to throw {@link IllegalArgumentException}.
     */
    public static String sanitizeEtag(String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > MAX_ETAG_LENGTH) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            // Printable US-ASCII only (0x20..0x7E); rejects CR/LF/CTL/non-ASCII.
            if (c < 0x20 || c > 0x7E) {
                return null;
            }
        }
        return trimmed;
    }

    private static String trimTrailingSlash(String url) {
        if (url.endsWith("/")) {
            return url.substring(0, url.length() - 1);
        }
        return url;
    }
}
