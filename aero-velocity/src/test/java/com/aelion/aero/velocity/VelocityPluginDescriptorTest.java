package com.aelion.aero.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

class VelocityPluginDescriptorTest {

    /** The panel reads the installed version from this file and sends no modules to an older Aero. */
    @Test
    void descriptorHasTheBuildVersion() throws Exception {
        try (InputStream in = AeroVelocityPlugin.class.getResourceAsStream("/velocity-plugin.json")) {
            JsonNode descriptor = new ObjectMapper().readTree(in);
            assertEquals("aelionaero", descriptor.path("id").asText());
            assertEquals(System.getProperty("aero.version"), descriptor.path("version").asText());
        }
    }
}
