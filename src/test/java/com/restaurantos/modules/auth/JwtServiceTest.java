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
    void refusesMissingShortOrPublishedSigningSecrets() {
        for (String secret : new String[]{null, "", " ".repeat(40), "too-short",
                "local-development-secret-change-this-to-a-long-random-secret-at-least-32-bytes",
                "replace-with-a-random-secret-of-at-least-32-bytes"}) {
            var error = assertThrows(IllegalArgumentException.class,
                () -> new JwtService(secret, 60, "test-issuer", "test-workspace"));
            assertTrue(error.getMessage().startsWith("JWT_SECRET must be set"));
        }
    }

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

    @Test void workspaceTokenIsRestrictedAndCannotOutliveItsSource() {
        UUID tenant = UUID.randomUUID();
        var source = new JwtService.Session(UUID.randomUUID(), Instant.now().plusSeconds(120));
        var scope = new WorkspaceScope(tenant, false, source.id());
        var claims = jwt.parse(jwt.issueWorkspace(user, "staff@example.test", scope, source, null));
        assertEquals(scope, WorkspaceScope.from(claims));
        assertEquals(List.of("TENANT_USER"), claims.get("authorities", List.class));
        assertFalse(JwtService.session(claims).expiresAt().isAfter(source.expiresAt()));
        assertNotEquals(source.id(), JwtService.session(claims).id());
        assertNull(WorkspaceScope.from(jwt.parse(jwt.issue(user, "staff@example.test", List.of("TENANT_USER")))));
        assertTrue(scope.allowsPath("/api/v1/tenants/" + tenant + "/orders"));
        assertFalse(scope.allowsPath("/api/v1/tenants/" + UUID.randomUUID() + "/orders"));
        assertFalse(scope.allowsPath("/api/v1/platform/audit"));
        assertFalse(scope.allowsPath("/api/v1/auth/workspace/issue"));
        assertTrue(scope.allowsPath("/api/v1/auth/logout"));
        var admin = new WorkspaceScope(null, true, source.id());
        assertTrue(admin.allowsPath("/api/v1/platform/audit"));
        assertFalse(admin.allowsTenant(tenant));
        assertFalse(admin.allowsPath("/api/v1/tenants/" + tenant + "/orders"));
    }

    private io.jsonwebtoken.JwtBuilder token(String issuer, String audience) {
        return Jwts.builder().subject(user.toString()).issuer(issuer).audience().add(audience).and()
                .id(UUID.randomUUID().toString());
    }
}
