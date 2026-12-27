package com.restaurantos.modules.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

@Service
public class JwtService {
    private final SecretKey key;
    private final long expirationMinutes;
    private final String issuer;
    private final String audience;
    private final JwtParser parser;

    public record Session(UUID id, Instant expiresAt, UUID sourceId, Instant sourceExpiresAt) {
        public Session(UUID id, Instant expiresAt) { this(id, expiresAt, null, null); }
    }

    public JwtService(@Value("${restaurantos.security.jwt-secret}") String secret,
                      @Value("${restaurantos.security.jwt-expiration-minutes:60}") long expirationMinutes,
                      @Value("${restaurantos.security.jwt-issuer:orvilo}") String issuer,
                      @Value("${restaurantos.security.jwt-audience:orvilo-workspace}") String audience) {
        if (expirationMinutes <= 0 || issuer.isBlank() || audience.isBlank()) {
            throw new IllegalArgumentException("Workspace token issuer, audience and a positive lifetime are required");
        }
        requireStrongSecret(secret);
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expirationMinutes = expirationMinutes;
        this.issuer = issuer;
        this.audience = audience;
        this.parser = Jwts.parser().verifyWith(key).requireIssuer(issuer).requireAudience(audience)
                .build();
    }

    /** This repository's old development default is public knowledge and must never sign a session. */
    private static void requireStrongSecret(String secret) {
        if (secret == null || secret.isBlank() || secret.startsWith("local-development-secret")
                || secret.startsWith("replace-with-") || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException(
                "JWT_SECRET must be set to a private random value of at least 32 bytes, for example from: openssl rand -base64 48");
        }
    }

    public String issue(UUID userId, String email, List<String> authorities) {
        return issue(userId, email, authorities, null);
    }

    public String issue(UUID userId, String email, List<String> authorities, String mfaEnrollmentId) {
        Instant now = Instant.now();
        return Jwts.builder().issuer(issuer).audience().add(audience).and()
                .id(UUID.randomUUID().toString()).subject(userId.toString()).claim("email", email)
                .claim("platformMfa", mfaEnrollmentId)
                .claim("authorities", authorities).issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(expirationMinutes * 60)))
                .signWith(key, Jwts.SIG.HS256).compact();
    }

    /** Identity credentials are only accepted by workspace issuance and logout, not business APIs. */
    public String issueIdentity(UUID userId, String email, List<String> authorities, String mfaEnrollmentId) {
        Instant now = Instant.now();
        return Jwts.builder().issuer(issuer).audience().add(audience).and()
                .id(UUID.randomUUID().toString()).subject(userId.toString()).claim("email", email)
                .claim("platformMfa", mfaEnrollmentId).claim("authorities", authorities)
                .claim("identityOnly", true).issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(expirationMinutes * 60)))
                .signWith(key, Jwts.SIG.HS256).compact();
    }

    /** Native app identity token cannot be exchanged through browser transfer endpoints. */
    public String issueMobileIdentity(UUID userId, String email) {
        Instant now = Instant.now();
        return Jwts.builder().issuer(issuer).audience().add(audience).and()
                .id(UUID.randomUUID().toString()).subject(userId.toString()).claim("email", email)
                .claim("authorities", List.of("TENANT_USER")).claim("identityOnly", true)
                .claim("mobileIdentity", true).issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(expirationMinutes * 60)))
                .signWith(key, Jwts.SIG.HS256).compact();
    }

    public static boolean mobileIdentity(Claims claims) {
        return Boolean.TRUE.equals(claims.get("mobileIdentity", Boolean.class));
    }

    public static boolean identityOnly(Claims claims) {
        return Boolean.TRUE.equals(claims.get("identityOnly", Boolean.class));
    }

    /** Scope is server-selected; a workspace cannot outlive the identity session that issued it. */
    public String issueWorkspace(UUID userId, String email, WorkspaceScope scope,
                                 Session source, String mfaEnrollmentId) {
        if (!scope.sourceSessionId().equals(source.id()))
            throw new IllegalArgumentException("Workspace source mismatch");
        Instant now = Instant.now();
        Instant expires = now.plusSeconds(expirationMinutes * 60);
        if (source.expiresAt().isBefore(expires)) expires = source.expiresAt();
        if (!expires.isAfter(now)) throw new IllegalArgumentException("Source session expired");
        List<String> authorities = scope.platform() ? List.of("PLATFORM_ADMIN") : List.of("TENANT_USER");
        var builder = Jwts.builder().issuer(issuer).audience().add(audience).and()
                .id(UUID.randomUUID().toString()).subject(userId.toString()).claim("email", email)
                .claim("authorities", authorities).claim("workspaceKind", scope.platform() ? "PLATFORM" : "TENANT")
                .claim("workspaceSource", source.id().toString())
                .claim("workspaceSourceExpiry", source.expiresAt().getEpochSecond())
                .issuedAt(Date.from(now)).expiration(Date.from(expires));
        if (scope.tenantId() != null) builder.claim("workspaceTenant", scope.tenantId().toString());
        if (scope.platform()) builder.claim("platformMfa", mfaEnrollmentId);
        return builder.signWith(key, Jwts.SIG.HS256).compact();
    }

    public Claims parse(String token) {
        var signed = parser.parseSignedClaims(token);
        if (!Jwts.SIG.HS256.getId().equals(signed.getHeader().getAlgorithm())) {
            throw new MalformedJwtException("Unsupported workspace signature algorithm");
        }
        var claims = signed.getPayload();
        if (claims.getSubject() == null || claims.getExpiration() == null || claims.getId() == null) {
            throw new MalformedJwtException("Workspace session claims are incomplete");
        }
        return claims;
    }

    /** A token without an issue time is treated as older than any password change. */
    public static Instant issuedAt(Claims claims) {
        return claims.getIssuedAt() == null ? Instant.EPOCH : claims.getIssuedAt().toInstant();
    }

    public static Session session(Claims claims) {
        Instant expiry = claims.getExpiration().toInstant();
        String source = claims.get("workspaceSource", String.class);
        if (source == null) return new Session(UUID.fromString(claims.getId()), expiry);
        Number sourceExpiry = claims.get("workspaceSourceExpiry", Number.class);
        Instant sourceEnd = sourceExpiry == null ? expiry : Instant.ofEpochSecond(sourceExpiry.longValue());
        if (sourceEnd.isBefore(expiry)) throw new IllegalArgumentException("Invalid source lifetime");
        return new Session(UUID.fromString(claims.getId()), expiry, UUID.fromString(source), sourceEnd);
    }
}
