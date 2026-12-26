package com.restaurantos.config;

import org.junit.jupiter.api.Test;
import org.springframework.web.cors.CorsConfiguration;
import static org.junit.jupiter.api.Assertions.*;

class TenantOriginsTest {
    @Test void permitsConfiguredHttpsNamespaceWithoutPermittingUnrelatedHosts() {
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(TenantOrigins.exact("https://legacy.example.com", "orvilo.byraju.in"));
        cors.setAllowedOriginPatterns(TenantOrigins.patterns("orvilo.byraju.in"));
        assertEquals("https://orvilo.byraju.in", cors.checkOrigin("https://orvilo.byraju.in"));
        assertEquals("https://abc.orvilo.byraju.in", cors.checkOrigin("https://abc.orvilo.byraju.in"));
        assertEquals("https://legacy.example.com", cors.checkOrigin("https://legacy.example.com"));
        assertNull(cors.checkOrigin("http://abc.orvilo.byraju.in"));
        assertNull(cors.checkOrigin("https://abc.orvilo.byraju.in.evil.com"));
        assertNull(cors.checkOrigin("https://byraju.in"));
    }

    @Test void rejectsInvalidConfiguredDomains() {
        assertThrows(IllegalArgumentException.class, () -> TenantOrigins.patterns("*.byraju.in"));
        assertTrue(TenantOrigins.patterns("").isEmpty());
    }
}
