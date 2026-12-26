package com.restaurantos.modules.auth;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformAdminMfaTest {
    @Test
    void temporarySignInRequiresANewSessionOnceMfaIsReenabled() {
        UUID user = UUID.randomUUID();
        var json = new ObjectMapper();
        var paused = new PlatformAdminMfa(null, json, "", false);
        var required = new PlatformAdminMfa(null, json, "", true);
        var temporary = paused.verify(user, null);

        assertEquals(PlatformAdminMfa.Status.TEMPORARILY_DISABLED, temporary.status());
        assertTrue(paused.authorizes(user, temporary.enrollmentId()));
        assertFalse(paused.authorizes(user, null));
        assertFalse(required.authorizes(user, temporary.enrollmentId()));
        assertEquals(PlatformAdminMfa.Status.NOT_ENROLLED, required.verify(user, null).status());
    }

    @Test
    void matchesTheSixDigitReductionOfRfc6238Sha1Vectors() {
        byte[] seed = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        assertEquals("287082", PlatformAdminMfa.totp(seed, 59L / 30));
        assertEquals("081804", PlatformAdminMfa.totp(seed, 1_111_111_109L / 30));
        assertEquals("050471", PlatformAdminMfa.totp(seed, 1_111_111_111L / 30));
        assertEquals("005924", PlatformAdminMfa.totp(seed, 1_234_567_890L / 30));
    }
}
