package com.aelion.aero.common.control;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BackendKickFallbackPolicyTest {

    @Test
    void infrastructureDisconnectsFallBackToLobby() {
        assertTrue(BackendKickFallbackPolicy.shouldFallback(null));
        assertTrue(BackendKickFallbackPolicy.shouldFallback(""));
        assertTrue(BackendKickFallbackPolicy.shouldFallback("Server closed"));
        assertTrue(BackendKickFallbackPolicy.shouldFallback("Server is restarting"));
        assertTrue(BackendKickFallbackPolicy.shouldFallback("Server is shutting down."));
        assertTrue(BackendKickFallbackPolicy.shouldFallback("ReadTimeoutException : null"));
    }

    @Test
    void moderationKicksDoNotRedirect() {
        assertFalse(BackendKickFallbackPolicy.shouldFallback("You are banned from this server."));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("Kicked by Aelion Aero."));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("You are not whitelisted on this server!"));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("Kicked for cheating / unfair advantage"));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("You are already connected to this proxy!"));
    }
}
