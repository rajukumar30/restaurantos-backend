package com.restaurantos.modules.orders.service.impl;

import com.restaurantos.modules.orders.dto.GuestCustomerDto.PhoneRequest;
import com.restaurantos.modules.orders.dto.GuestCustomerDto.VerifyRequest;
import com.restaurantos.modules.orders.service.GuestCustomerHistoryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "restaurantos.bootstrap.admin-email=",
    "restaurantos.bootstrap.admin-password=",
    "restaurantos.billing.invoice-cron=-",
    "restaurantos.billing.reminder-cron=-",
    "restaurantos.billing.email-enabled=false",
    "restaurantos.customer-auth.demo-otp-enabled=true"
})
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class GuestCustomerHistoryPostgresTest {
    @Autowired private GuestCustomerHistoryService service;
    @Autowired private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("ORVILO_TEST_DATABASE"));
        registry.add("spring.datasource.username", () -> "orvilo");
        registry.add("spring.datasource.password", () -> "test");
    }

    @Test
    void rejectsExpiredReplayedAndOverLimitCodesAndStoresOnlyTokenVerifier() throws Exception {
        String qr = table();
        String anotherTenant = table();
        UUID challenge = service.request(qr, new PhoneRequest("+919876543210")).challengeId();
        for (int i = 0; i < 5; i++) {
            assertEquals(401, rejected(() -> service.verify(qr, new VerifyRequest(challenge, "000000"))));
        }
        assertEquals(5, jdbc.queryForObject("SELECT attempts FROM guest_otp_challenges WHERE id=?", Integer.class, challenge));
        assertEquals(401, rejected(() -> service.verify(qr, new VerifyRequest(challenge, "123456"))));

        UUID expired = service.request(qr, new PhoneRequest("+919876543210")).challengeId();
        jdbc.update("UPDATE guest_otp_challenges SET expires_at=NOW()-INTERVAL '1 second' WHERE id=?", expired);
        assertEquals(401, rejected(() -> service.verify(qr, new VerifyRequest(expired, "123456"))));

        UUID fresh = service.request(qr, new PhoneRequest("+919876543210")).challengeId();
        assertEquals(401, rejected(() -> service.verify(anotherTenant, new VerifyRequest(fresh, "123456"))));
        var session = service.verify(qr, new VerifyRequest(fresh, "123456"));
        assertEquals(401, rejected(() -> service.verify(qr, new VerifyRequest(fresh, "123456"))));
        String token = session.accessToken();
        String verifier = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8)));
        assertNotEquals(token, verifier);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM guest_customer_sessions WHERE token_hash=?",
                Integer.class, verifier));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM guest_customer_sessions WHERE token_hash=?",
                Integer.class, token));
        assertEquals(401, rejected(() -> service.orders(anotherTenant, "Bearer " + token)));
        assertTrue(service.orders(qr, "Bearer " + token).isEmpty());
        jdbc.update("UPDATE guest_customer_sessions SET expires_at=NOW()-INTERVAL '1 second' WHERE token_hash=?", verifier);
        assertEquals(401, rejected(() -> service.orders(qr, "Bearer " + token)));
    }

    @Test
    void enforcesIssuanceLimitAcrossConcurrentRequests() throws Exception {
        String qr = table();
        try (var pool = Executors.newFixedThreadPool(5)) {
            var calls = IntStream.range(0, 5).mapToObj(i -> (Callable<Integer>) () -> {
                try {
                    service.request(qr, new PhoneRequest("+919876543210"));
                    return 200;
                } catch (ResponseStatusException e) {
                    return e.getStatusCode().value();
                }
            }).toList();
            var results = pool.invokeAll(calls);
            var statuses = new java.util.ArrayList<Integer>();
            for (var result : results) statuses.add(result.get());
            assertEquals(3, statuses.stream().filter(status -> status == 200).count());
            assertEquals(2, statuses.stream().filter(status -> status == 429).count());
        }
    }

    private String table() {
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID();
        String token = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain) VALUES(?,'OTP test',?,?)",
                tenant, tenant.toString(), tenant.toString());
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Test','OTP')", branch, tenant);
        jdbc.update("""
                INSERT INTO restaurant_tables(tenant_id,branch_id,table_number,display_name,qr_token)
                VALUES(?,?,'01','Test table',?)
                """, tenant, branch, token);
        return token;
    }

    private int rejected(org.junit.jupiter.api.function.Executable action) {
        return assertThrows(ResponseStatusException.class, action).getStatusCode().value();
    }
}
