package com.aelion.aero.common.json;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * Shared Jackson mappers for control + panel JSON with bounded {@link StreamReadConstraints}.
 */
public final class AeroJson {

    public static final int MAX_NESTING_DEPTH = 32;
    public static final int MAX_STRING_LENGTH = 2 * 1024 * 1024;
    public static final int MAX_NUMBER_LENGTH = 256;
    public static final int MAX_NAME_LENGTH = 1024;

    private static final StreamReadConstraints CONSTRAINTS = StreamReadConstraints.builder()
            .maxNestingDepth(MAX_NESTING_DEPTH)
            .maxStringLength(MAX_STRING_LENGTH)
            .maxNumberLength(MAX_NUMBER_LENGTH)
            .maxNameLength(MAX_NAME_LENGTH)
            .build();

    private static final ObjectMapper MAPPER = buildMapper(true);
    private static final ObjectMapper SECRET_MAPPER = buildMapper(false);

    private AeroJson() {
    }

    private static ObjectMapper buildMapper(boolean includeSourceInLocation) {
        JsonFactory factory = JsonFactory.builder()
                .streamReadConstraints(CONSTRAINTS)
                .configure(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION, includeSourceInLocation)
                .build();
        return new ObjectMapper(factory)
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false);
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }

    /**
     * Mapper with source-snippet location reporting disabled, used when reading secret files
     * ({@code aero.ae}) so parse exceptions cannot leak adjacent token fragments into logs.
     */
    public static ObjectMapper secretMapper() {
        return SECRET_MAPPER;
    }
}
