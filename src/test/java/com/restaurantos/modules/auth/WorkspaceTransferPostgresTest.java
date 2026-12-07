package com.restaurantos.modules.auth;

import com.restaurantos.modules.auth.repository.WorkspaceTransferDao;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "restaurantos.security.jwt-secret=synthetic-orvilo-transfer-ci-key-for-isolated-tests",
    "restaurantos.bootstrap.admin-email=",
    "restaurantos.bootstrap.admin-password=",
    "restaurantos.billing.invoice-cron=-",
    "restaurantos.billing.reminder-cron=-",
    "restaurantos.billing.email-enabled=false"
})
@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class WorkspaceTransferPostgresTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired WorkspaceTransferService transfers;
    @Autowired WorkspaceTransferDao dao;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("ORVILO_TEST_DATABASE"));
        registry.add("spring.datasource.username", () -> "orvilo");
        registry.add("spring.datasource.password", () -> "test");
    }

    @Test void normalizedEmailIsGloballyUniqueAcrossCaseAndWhitespace() {
        UUID user = UUID.randomUUID(), duplicate = UUID.randomUUID();
        String email = user + "@example.test";
        try {
            jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Original',?,'not-a-real-password')", user, email);
            assertThrows(org.springframework.dao.DuplicateKeyException.class, () ->
                jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Duplicate',?,'not-a-real-password')",
                    duplicate, " " + email.toUpperCase(java.util.Locale.ROOT) + " "));
            assertEquals(1, jdbc.queryForObject("SELECT count(*)::int FROM app_users WHERE lower(btrim(email))=?", Integer.class, email));
        } finally {
            jdbc.update("DELETE FROM app_users WHERE id IN (?,?)", user, duplicate);
        }
    }

    @Test void atomicConsumptionRejectsReplayWrongProofAndRevokedSource() throws Exception {
        UUID user = UUID.randomUUID(), tenant = UUID.randomUUID(), sourceId = UUID.randomUUID();
        String label = "test-" + tenant.toString();
        String origin = "https://" + label + ".orvilo.byraju.in";
        String verifier = "v".repeat(43);
        var session = new JwtService.Session(sourceId, Instant.now().plusSeconds(300));
        try {
            jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Transfer test',?,'not-a-real-password')",
                user, user + "@example.test");
            jdbc.update("INSERT INTO tenants(id,name,slug,subdomain) VALUES(?,'Transfer test',?,?)", tenant, label, label);
            var issued = transfers.issue(user, session, tenant, label, WorkspaceTransferService.challenge(verifier));
            assertThrows(ResponseStatusException.class, () -> transfers.redeem(issued.code(), verifier, origin + ".invalid", tenant, label));
            assertThrows(ResponseStatusException.class, () -> transfers.redeem(issued.code(), "x".repeat(43), origin, tenant, label));
            assertThrows(ResponseStatusException.class, () -> transfers.redeem(issued.code(), verifier, origin, UUID.randomUUID(), label));
            var start = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                java.util.concurrent.Callable<Boolean> attempt = () -> {
                    start.await();
                    try {
                        return user.equals(transfers.redeem(issued.code(), verifier, origin, tenant, label).userId());
                    } catch (ResponseStatusException denied) {
                        return false;
                    }
                };
                var first = executor.submit(attempt);
                var second = executor.submit(attempt);
                start.countDown();
                assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            }
            var revoked = transfers.issue(user, session, tenant, label, WorkspaceTransferService.challenge(verifier));
            jdbc.update("INSERT INTO revoked_workspace_sessions(session_id,expires_at) VALUES (?,?)", sourceId, java.sql.Timestamp.from(session.expiresAt()));
            assertThrows(ResponseStatusException.class, () -> transfers.redeem(revoked.code(), verifier, origin, tenant, label));
            jdbc.update("DELETE FROM revoked_workspace_sessions WHERE session_id=?", sourceId);
            var expired = transfers.issue(user, session, tenant, label, WorkspaceTransferService.challenge(verifier));
            jdbc.update("UPDATE workspace_transfer_codes SET expires_at=CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE code_hash=?", WorkspaceTransferService.hashCode(expired.code()));
            assertThrows(ResponseStatusException.class, () -> transfers.redeem(expired.code(), verifier, origin, tenant, label));
            dao.deleteExpired();
        } finally {
            jdbc.update("DELETE FROM workspace_transfer_codes WHERE user_id=?", user);
            jdbc.update("DELETE FROM revoked_workspace_sessions WHERE session_id=?", sourceId);
            jdbc.update("DELETE FROM app_users WHERE id=?", user);
            jdbc.update("DELETE FROM tenants WHERE id=?", tenant);
        }
    }
}
