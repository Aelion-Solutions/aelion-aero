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

    @Test
    void customAdminAntiCheatAndNonEnglishKicksDoNotRedirect() {
        assertFalse(BackendKickFallbackPolicy.shouldFallback("Stop griefing!"));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("Flying is not enabled on this server"));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("Too many packets"));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("Gesperrt wegen Regelverstoß"));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("Banni du serveur"));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("Expulsado por AFK"));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("Server closed - You are banned"));
    }

    @Test
    void drainingBackendFallsBackUnlessModerationReason() {
        assertTrue(BackendKickFallbackPolicy.shouldFallback("Maintenance rollout", true));
        assertFalse(BackendKickFallbackPolicy.shouldFallback("You are banned", true));
    }
}
