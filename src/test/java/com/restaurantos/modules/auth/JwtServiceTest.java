package com.restaurantos.modules.auth;

import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class JwtServiceTest {
    private static final String SECRET = "synthetic-ci-only-workspace-signer-with-over-forty-eight-test-bytes";
    private final JwtService jwt = new JwtService(SECRET, 60, "test-issuer", "test-workspace");
    private final UUID user = UUID.randomUUID();

    @Test
    void issuesWorkspaceClaimsAndUniqueSessionIds() {
        var claims = jwt.parse(jwt.issue(user, "staff@example.test", List.of("TENANT_USER")));
        var other = jwt.parse(jwt.issue(user, "staff@example.test", List.of("TENANT_USER")));
        assertEquals(user.toString(), claims.getSubject());
        assertEquals("test-issuer", claims.getIssuer());
        assertEquals(java.util.Set.of("test-workspace"), claims.getAudience());
        assertTrue(JwtService.session(claims).expiresAt().isAfter(Instant.now()));
        assertNotEquals(JwtService.session(claims).id(), JwtService.session(other).id());
    }

    @Test
    void rejectsWrongIssuerAudienceAlgorithmExpiryAndMissingSessionClaims() {
        var key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        var validUntil = Date.from(Instant.now().plusSeconds(60));
        var expired = Date.from(Instant.now().minusSeconds(60));
        assertThrows(JwtException.class, () -> jwt.parse(
                token("another-issuer", "test-workspace").expiration(validUntil).signWith(key, Jwts.SIG.HS256).compact()));
        assertThrows(JwtException.class, () -> jwt.parse(
                token("test-issuer", "another-audience").expiration(validUntil).signWith(key, Jwts.SIG.HS256).compact()));
        assertThrows(JwtException.class, () -> jwt.parse(
                token("test-issuer", "test-workspace").expiration(validUntil).signWith(key, Jwts.SIG.HS384).compact()));
        assertThrows(JwtException.class, () -> jwt.parse(
                token("test-issuer", "test-workspace").expiration(expired).signWith(key, Jwts.SIG.HS256).compact()));
        assertThrows(JwtException.class, () -> jwt.parse(
                token("test-issuer", "test-workspace").signWith(key, Jwts.SIG.HS256).compact()));
        assertThrows(JwtException.class, () -> jwt.parse(
                token("test-issuer", "test-workspace").id(null).expiration(validUntil).signWith(key, Jwts.SIG.HS256).compact()));
    }

    private io.jsonwebtoken.JwtBuilder token(String issuer, String audience) {
        return Jwts.builder().subject(user.toString()).issuer(issuer).audience().add(audience).and()
                .id(UUID.randomUUID().toString());
    }
}
