package com.aelion.aero.bungee;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ListenerVisibilityTest {

    /** BungeeCord calls handlers by reflection without making them accessible. */
    @ParameterizedTest
    @ValueSource(classes = {BackendPlayerRouter.class, BungeeFleetNotifyBridge.class})
    void bungeeCordCanCallTheHandlers(Class<?> listener) {
        assertTrue(Modifier.isPublic(listener.getModifiers()));
    }
}
