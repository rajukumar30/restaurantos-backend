package com.restaurantos.modules.auth;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PlatformAdminMfaTest {
    @Test
    void matchesTheSixDigitReductionOfRfc6238Sha1Vectors() {
        byte[] seed = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        assertEquals("287082", PlatformAdminMfa.totp(seed, 59L / 30));
        assertEquals("081804", PlatformAdminMfa.totp(seed, 1_111_111_109L / 30));
        assertEquals("050471", PlatformAdminMfa.totp(seed, 1_111_111_111L / 30));
        assertEquals("005924", PlatformAdminMfa.totp(seed, 1_234_567_890L / 30));
    }
}
