package com.aelion.aero.common.api;

import java.util.Collections;
import java.util.List;

/**
 * Result of a conditional HTTP GET ({@code If-None-Match} / {@code ETag}).
 */
public final class ConditionalListResult<T> {

    private final boolean notModified;
    private final List<T> items;
    private final String etag;

    private ConditionalListResult(boolean notModified, List<T> items, String etag) {
        this.notModified = notModified;
        this.items = items == null ? Collections.<T>emptyList() : items;
        this.etag = etag;
    }

    public static <T> ConditionalListResult<T> notModified(String etag) {
        return new ConditionalListResult<T>(true, Collections.<T>emptyList(), etag);
    }

    public static <T> ConditionalListResult<T> modified(List<T> items, String etag) {
        return new ConditionalListResult<T>(false, items, etag);
    }

    public boolean isNotModified() {
        return notModified;
    }

    public List<T> items() {
        return items;
    }

    public String etag() {
        return etag;
    }
}
