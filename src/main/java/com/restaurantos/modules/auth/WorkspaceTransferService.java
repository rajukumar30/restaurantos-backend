package com.restaurantos.modules.auth;

import com.restaurantos.modules.auth.repository.WorkspaceTransferDao;
import com.restaurantos.modules.platform.ReservedRestaurantDomains;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Internal transfer primitive. Not an authentication endpoint.
 * Callers must authenticate the source and independently authorize the target
 * membership or platform role before issuance and again before JWT issuance.
 */
@Service
public class WorkspaceTransferService {
    private static final Pattern PROOF = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Pattern DOMAIN = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+");
    private final WorkspaceTransferDao dao;
    private final String baseDomain;
    private final SecureRandom random = new SecureRandom();

    public WorkspaceTransferService(WorkspaceTransferDao dao,
            @Value("${restaurantos.tenant-base-domain:orvilo.byraju.in}") String baseDomain) {
        this.dao = dao;
        this.baseDomain = baseDomain.trim().toLowerCase(Locale.ROOT).replaceFirst("\\.$", "");
        if (!this.baseDomain.isEmpty() && (this.baseDomain.length() > 253 || !DOMAIN.matcher(this.baseDomain).matches()))
            throw new IllegalArgumentException("Invalid tenant base domain");
    }

    public record Issued(String code, Instant expiresAt) {
        @Override public String toString() { return "Issued[code=REDACTED, expiresAt=" + expiresAt + "]"; }
    }

    @Transactional
    public Issued issue(UUID userId, JwtService.Session source, UUID tenantId, String destinationLabel, String challenge) {
        return issue(userId, source, tenantId, destinationLabel, challenge, null);
    }

    @Transactional
    public Issued issue(UUID userId, JwtService.Session source, UUID tenantId, String destinationLabel, String challenge, String sourceMfa) {
        if (userId == null || source == null || !validProof(challenge))
            throw invalid();
        String origin = destinationOrigin(tenantId, destinationLabel);
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(60);
        if (source.expiresAt().isBefore(expiresAt)) expiresAt = source.expiresAt();
        if (!expiresAt.isAfter(now)) throw invalid();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        dao.deleteExpired();
        dao.insert(hashCode(code), userId, source.id(), tenantId, origin, challenge, expiresAt, source.expiresAt(), sourceMfa);
        return new Issued(code, expiresAt);
    }

    // Commit consumption before the caller attempts to issue a new credential.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public WorkspaceTransferDao.Grant redeem(String code, String verifier, String actualOrigin,
                                              UUID tenantId, String destinationLabel) {
        String expected = destinationOrigin(tenantId, destinationLabel);
        if (!validProof(code) || !validProof(verifier) || !expected.equals(actualOrigin)) throw invalid();
        WorkspaceTransferDao.Grant grant = dao.consume(hashCode(code), expected, challenge(verifier), tenantId)
                .orElseThrow(WorkspaceTransferService::invalid);
        return grant;
    }

    private String destinationOrigin(UUID tenantId, String label) {
        if (baseDomain.isEmpty() || label == null || !LABEL.matcher(label).matches()
                || (tenantId == null ? !"admin".equals(label) : ReservedRestaurantDomains.contains(label)))
            throw invalid();
        String host = label + "." + baseDomain;
        if (host.length() > 253) throw invalid();
        return "https://" + host;
    }

    private static boolean validProof(String value) {
        return value != null && PROOF.matcher(value).matches();
    }

    private static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String hashCode(String value) {
        return HexFormat.of().formatHex(digest(value));
    }

    static String challenge(String verifier) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest(verifier));
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired workspace transfer");
    }
}
