package com.restaurantos.modules.auth.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PasswordDao {
    private final JdbcTemplate jdbc;

    public PasswordDao(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Replaces the password only if it is still the one the caller verified. */
    public boolean replaceVerified(UUID userId, String verifiedHash, String newHash, Instant sessionsValidFrom) {
        int updated = jdbc.update("""
            UPDATE app_users SET password_hash=?,sessions_valid_from=?,updated_at=NOW()
            WHERE id=? AND password_hash=?
            """, newHash, Timestamp.from(sessionsValidFrom), userId, verifiedHash);
        if (updated == 1) endSignIns(userId);
        return updated == 1;
    }

    public void replace(UUID userId, String newHash, Instant sessionsValidFrom) {
        jdbc.update("UPDATE app_users SET password_hash=?,sessions_valid_from=?,updated_at=NOW() WHERE id=?",
            newHash, Timestamp.from(sessionsValidFrom), userId);
        endSignIns(userId);
    }

    /** Access tokens are ended by sessions_valid_from; these could otherwise mint a newer one. */
    private void endSignIns(UUID userId) {
        jdbc.update("DELETE FROM workspace_transfer_codes WHERE user_id=?", userId);
        jdbc.update("DELETE FROM mobile_refresh_sessions WHERE user_id=?", userId);
        jdbc.update("DELETE FROM password_reset_tokens WHERE user_id=?", userId);
    }

    /** Returns false when this account was already sent a link after {@code notAfter}. */
    public boolean saveEmailToken(UUID userId, String hash, Instant now, Instant expiresAt, Instant notAfter) {
        return jdbc.update("""
            INSERT INTO password_reset_tokens(token_hash,user_id,channel,created_at,expires_at)
            VALUES(?,?,'EMAIL',?,?)
            ON CONFLICT(user_id,channel) DO UPDATE SET
              token_hash=EXCLUDED.token_hash,created_at=EXCLUDED.created_at,expires_at=EXCLUDED.expires_at
            WHERE password_reset_tokens.created_at <= ?
            """, hash, userId, Timestamp.from(now), Timestamp.from(expiresAt), Timestamp.from(notAfter)) == 1;
    }

    public void saveAdminToken(UUID userId, String hash, Instant now, Instant expiresAt) {
        jdbc.update("""
            INSERT INTO password_reset_tokens(token_hash,user_id,channel,created_at,expires_at)
            VALUES(?,?,'ADMIN',?,?)
            ON CONFLICT(user_id,channel) DO UPDATE SET
              token_hash=EXCLUDED.token_hash,created_at=EXCLUDED.created_at,expires_at=EXCLUDED.expires_at
            """, hash, userId, Timestamp.from(now), Timestamp.from(expiresAt));
    }

    public void deleteToken(String hash) {
        jdbc.update("DELETE FROM password_reset_tokens WHERE token_hash=?", hash);
    }

    public void deleteExpired() {
        jdbc.update("DELETE FROM password_reset_tokens WHERE expires_at <= CURRENT_TIMESTAMP");
    }

    /** Row locking makes concurrent redemption a single-winner operation. */
    public Optional<UUID> consume(String hash) {
        return jdbc.query("""
            DELETE FROM password_reset_tokens t
            WHERE t.token_hash=? AND t.expires_at > CURRENT_TIMESTAMP
              AND EXISTS (SELECT 1 FROM app_users u WHERE u.id=t.user_id AND u.status='ACTIVE')
              AND NOT EXISTS (SELECT 1 FROM platform_admins pa WHERE pa.user_id=t.user_id)
            RETURNING t.user_id
            """, (rs, row) -> rs.getObject(1, UUID.class), hash).stream().findFirst();
    }

    /** Platform administrators are never recoverable through a restaurant workflow. */
    public Optional<String> recoverableOwnerEmail(UUID tenantId, UUID userId) {
        return jdbc.query("""
            SELECT u.email FROM app_users u
            WHERE u.id=? AND u.status='ACTIVE'
              AND NOT EXISTS (SELECT 1 FROM platform_admins pa WHERE pa.user_id=u.id)
              AND EXISTS (SELECT 1 FROM tenant_users tu
                JOIN user_roles ur ON ur.tenant_id=tu.tenant_id AND ur.tenant_user_id=tu.id
                JOIN roles r ON r.id=ur.role_id AND r.tenant_id=ur.tenant_id
                WHERE tu.user_id=u.id AND tu.tenant_id=? AND tu.status='ACTIVE'
                  AND UPPER(r.role_key) IN ('OWNER','RESTAURANT_OWNER'))
            """, (rs, row) -> rs.getString(1), userId, tenantId).stream().findFirst();
    }

    public void auditOwnerLink(UUID actor, UUID tenantId) {
        jdbc.update("INSERT INTO platform_admin_audit_logs(actor_user_id,tenant_id,action) VALUES(?,?,?)",
            actor, tenantId, "OWNER_PASSWORD_RESET_ISSUED");
    }
}
