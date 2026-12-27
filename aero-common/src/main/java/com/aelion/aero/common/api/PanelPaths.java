package com.aelion.aero.common.api;

import com.aelion.aero.common.util.Strings;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

/**
 * Intended Aero panel REST paths (not necessarily live in cloud yet).
 */
public final class PanelPaths {

    public static final String V1 = "/api/aero/v1";
    public static final String HEALTH = V1 + "/health";
    public static final String SERVERS = V1 + "/servers";
    public static final String GROUPS = V1 + "/groups";
    public static final String SELF_STATUS = V1 + "/self/status";

    private PanelPaths() {
    }

    public static String server(String serverId) {
        if (Strings.isBlank(serverId)) {
            throw new IllegalArgumentException("serverId must not be blank");
        }
        String trimmed = serverId.trim();
        if (".".equals(trimmed) || "..".equals(trimmed)) {
            throw new IllegalArgumentException("serverId must not be a relative path segment");
        }
        try {
            String encoded = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20");
            return SERVERS + "/" + encoded;
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 unavailable", e);
        }
    }
}
