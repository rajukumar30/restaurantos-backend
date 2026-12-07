package com.restaurantos.modules.auth.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class WorkspaceTransferDao {
    private final JdbcTemplate jdbc;

    public WorkspaceTransferDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Grant(UUID userId, UUID sourceSessionId, UUID tenantId) {}

    public void insert(String codeHash, UUID userId, UUID sourceSessionId, UUID tenantId,
                       String destinationOrigin, String challenge, Instant expiresAt) {
        jdbc.update("""
            INSERT INTO workspace_transfer_codes
                (code_hash, user_id, source_session_id, tenant_id, destination_origin, proof_challenge, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """, codeHash, userId, sourceSessionId, tenantId, destinationOrigin, challenge, Timestamp.from(expiresAt));
    }

    /** PostgreSQL row locking makes concurrent redemption a single-winner operation. */
    public Optional<Grant> consume(String codeHash, String destinationOrigin, String challenge, UUID tenantId) {
        return jdbc.query("""
            DELETE FROM workspace_transfer_codes AS c
            WHERE c.code_hash = ? AND c.destination_origin = ? AND c.proof_challenge = ?
              AND c.tenant_id IS NOT DISTINCT FROM CAST(? AS uuid)
              AND c.expires_at > CURRENT_TIMESTAMP
              AND EXISTS (SELECT 1 FROM app_users u WHERE u.id = c.user_id AND u.status = 'ACTIVE')
              AND NOT EXISTS (SELECT 1 FROM revoked_workspace_sessions r WHERE r.session_id = c.source_session_id)
            RETURNING c.user_id, c.source_session_id, c.tenant_id
            """, (rs, i) -> new Grant(rs.getObject("user_id", UUID.class),
                rs.getObject("source_session_id", UUID.class), rs.getObject("tenant_id", UUID.class)),
            codeHash, destinationOrigin, challenge, tenantId).stream().findFirst();
    }

    public void deleteExpired() {
        jdbc.update("DELETE FROM workspace_transfer_codes WHERE expires_at <= CURRENT_TIMESTAMP");
    }
}
