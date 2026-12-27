package com.restaurantos.modules.auth.service.impl;

import com.restaurantos.modules.auth.PasswordResetMailer;
import com.restaurantos.modules.auth.PasswordRules;
import com.restaurantos.modules.auth.dto.PasswordDto.ResetLink;
import com.restaurantos.modules.auth.entity.AuthUser;
import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.auth.repository.PasswordDao;
import com.restaurantos.modules.auth.service.PasswordService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
public class PasswordServiceImpl implements PasswordService {
    private static final Logger log = LoggerFactory.getLogger(PasswordServiceImpl.class);
    private static final Duration EMAIL_LIFETIME = Duration.ofMinutes(30);
    private static final Duration EMAIL_INTERVAL = Duration.ofMinutes(5);
    private static final Duration ADMIN_LIFETIME = Duration.ofHours(24);
    private final AuthDao auth;
    private final PasswordDao dao;
    private final PasswordEncoder encoder;
    private final PasswordResetMailer mailer;
    private final SecureRandom random = new SecureRandom();

    public PasswordServiceImpl(AuthDao auth, PasswordDao dao, PasswordEncoder encoder, PasswordResetMailer mailer) {
        this.auth = auth;
        this.dao = dao;
        this.encoder = encoder;
        this.mailer = mailer;
    }

    @Override @Transactional
    public void change(UUID userId, String currentPassword, String newPassword) {
        PasswordRules.require(newPassword);
        AuthUser user = auth.activeIdentity(userId)
            .orElseThrow(() -> error(HttpStatus.FORBIDDEN, "Account access revoked"));
        // Not 401: the session is valid, and clients sign the person out on 401.
        if (!encoder.matches(currentPassword, user.passwordHash()))
            throw error(HttpStatus.BAD_REQUEST, "Your current password is incorrect.");
        if (encoder.matches(newPassword, user.passwordHash()))
            throw error(HttpStatus.BAD_REQUEST, "Choose a password different from your current one.");
        if (!dao.replaceVerified(userId, user.passwordHash(), encoder.encode(newPassword), sessionsValidFrom()))
            throw error(HttpStatus.CONFLICT, "Your password was changed elsewhere. Sign in again.");
        log.info("Security event action=PASSWORD_CHANGED userId={}", userId);
    }

    @Override
    public void requestEmailReset(String email) {
        if (!mailer.available())
            throw error(HttpStatus.SERVICE_UNAVAILABLE,
                "Password reset by email is not available. Staff: ask your restaurant owner. Owners: contact Orvilo.");
        mailer.submit(() -> sendEmailLink(email));
    }

    private void sendEmailLink(String email) {
        try {
            dao.deleteExpired();
            List<AuthUser> users = auth.findByEmail(email);
            if (users.size() != 1 || !"ACTIVE".equals(users.getFirst().status())
                    || auth.isPlatformAdmin(users.getFirst().id())) return;
            AuthUser user = users.getFirst();
            String token = newToken();
            Instant now = Instant.now();
            // The database decides, so repeated requests cannot flood an inbox from any number of networks.
            if (!dao.saveEmailToken(user.id(), hash(token), now, now.plus(EMAIL_LIFETIME), now.minus(EMAIL_INTERVAL))) return;
            try {
                mailer.send(user.email(), token, EMAIL_LIFETIME.toMinutes());
            } catch (RuntimeException failed) {
                dao.deleteToken(hash(token)); // Allow an immediate retry.
                throw failed;
            }
        } catch (RuntimeException failed) {
            log.warn("Password reset email failed: {}", failed.getClass().getSimpleName());
        }
    }

    @Override @Transactional
    public void redeem(String token, String newPassword) {
        PasswordRules.require(newPassword);
        UUID userId = dao.consume(hash(token)).orElseThrow(() ->
            error(HttpStatus.BAD_REQUEST, "This reset link is invalid, expired or already used."));
        dao.replace(userId, encoder.encode(newPassword), sessionsValidFrom());
        log.info("Security event action=PASSWORD_RESET userId={}", userId);
    }

    @Override @Transactional
    public void assign(UUID userId, String newPassword) {
        PasswordRules.require(newPassword);
        dao.replace(userId, encoder.encode(newPassword), sessionsValidFrom());
    }

    @Override @Transactional
    public ResetLink issueOwnerLink(UUID tenantId, UUID ownerId, UUID actor) {
        String email = dao.recoverableOwnerEmail(tenantId, ownerId).orElseThrow(() ->
            error(HttpStatus.NOT_FOUND, "No active owner account found for this restaurant."));
        String token = newToken();
        Instant now = Instant.now(), expires = now.plus(ADMIN_LIFETIME);
        dao.saveAdminToken(ownerId, hash(token), now, expires);
        dao.auditOwnerLink(actor, tenantId);
        return new ResetLink(email, token, expires);
    }

    /** Tokens carry whole seconds, so the current second counts as before the change. */
    private static Instant sessionsValidFrom() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}
