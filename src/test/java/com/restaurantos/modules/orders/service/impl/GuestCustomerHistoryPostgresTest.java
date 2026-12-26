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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
    "restaurantos.security.jwt-secret=synthetic-orvilo-guest-history-ci-key-for-isolated-tests",
    "restaurantos.bootstrap.admin-email=",
    "restaurantos.bootstrap.admin-password=",
    "restaurantos.billing.invoice-cron=-",
    "restaurantos.billing.reminder-cron=-",
    "restaurantos.billing.email-enabled=false",
    "restaurantos.customer-auth.demo-otp-enabled=true",
    "restaurantos.customer-auth.lookup-key="+ "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class GuestCustomerHistoryPostgresTest {
    @Autowired private GuestCustomerHistoryService service;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private GuestSmsVerification sms;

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
        UUID challenge = service.request(qr, new PhoneRequest("+919876543211")).challengeId();
        for (int i = 0; i < 5; i++) {
            assertEquals(401, rejected(() -> service.verify(qr, new VerifyRequest(challenge, "000000"))));
        }
        assertEquals(5, jdbc.queryForObject("SELECT attempts FROM guest_otp_challenges WHERE id=?", Integer.class, challenge));
        assertEquals(401, rejected(() -> service.verify(qr, new VerifyRequest(challenge, "123456"))));

        UUID expired = service.request(qr, new PhoneRequest("+919876543211")).challengeId();
        jdbc.update("UPDATE guest_otp_challenges SET expires_at=NOW()-INTERVAL '1 second' WHERE id=?", expired);
        assertEquals(401, rejected(() -> service.verify(qr, new VerifyRequest(expired, "123456"))));

        UUID fresh = service.request(qr, new PhoneRequest("+919876543211")).challengeId();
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
                    service.request(qr, new PhoneRequest("+919876543212"));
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

    @Test
    void providerApprovedSessionsRecoverTheSameOrderOnTwoDevicesAndRevokeIndependently() {
        String qr = table();
        String anotherTenant = table();
        String phone = "+919876543213", code = "654321", sid = "VE" + "1".repeat(32);
        UUID table = jdbc.queryForObject("SELECT id FROM restaurant_tables WHERE qr_token=?", UUID.class, qr);
        UUID order = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO restaurant_orders(id,tenant_id,branch_id,table_id,order_number,customer_phone,total_amount)
                SELECT ?,tenant_id,branch_id,id,'HISTORY-01',?,75.00 FROM restaurant_tables WHERE id=?
                """, order, phone, table);
        when(sms.configured()).thenReturn(true);
        when(sms.start(phone)).thenReturn(sid);
        assertEquals(401,rejected(() -> service.orders(qr,null)));
        var request = service.request(qr,new PhoneRequest(phone));
        assertNull(request.demoCode());
        assertEquals(401,rejected(() -> service.verify(qr,new VerifyRequest(request.challengeId(),code))));
        when(sms.approved(sid,phone,code)).thenReturn(true);
        var first = service.verify(qr,new VerifyRequest(request.challengeId(),code));
        var second = service.verify(qr,new VerifyRequest(service.request(qr,new PhoneRequest(phone)).challengeId(),code));
        assertNotEquals(first.accessToken(),second.accessToken());
        String firstAuth = "Bearer " + first.accessToken(), secondAuth = "Bearer " + second.accessToken();
        assertEquals(order,service.orders(qr,firstAuth).getFirst().orderId());
        assertEquals(order,service.orders(qr,secondAuth).getFirst().orderId());
        assertEquals(401,rejected(() -> service.orders(anotherTenant,firstAuth)));
        service.revoke(qr,firstAuth);
        assertEquals(401,rejected(() -> service.orders(qr,firstAuth)));
        assertEquals(order,service.orders(qr,secondAuth).getFirst().orderId());
    }

    @Test
    void pickupHistoryOnlyIncludesPaidOrdersLinkedToTheVerifiedAccount() {
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tenants(id,name,slug,subdomain,service_type)
                VALUES(?,'Pickup history',?,?,'SELF_SERVICE_DINE_IN')
                """,tenant,tenant.toString(),tenant.toString());
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Test','PH')",branch,tenant);
        String route = "pickup:" + branch;
        String phone = "+919876543214", code = "654321", sid = "VE" + "2".repeat(32);
        when(sms.configured()).thenReturn(true);
        when(sms.start(phone)).thenReturn(sid);
        when(sms.approved(sid,phone,code)).thenReturn(true);
        String auth = "Bearer " + service.verify(route,new VerifyRequest(
                service.request(route,new PhoneRequest(phone)).challengeId(),code)).accessToken();
        assertNull(service.accountForPickup(branch,phone,null));
        assertNull(service.accountForPickup(branch,"+919876543219",auth));
        UUID account = service.accountForPickup(branch,phone,auth);
        assertNotNull(account);
        UUID linked = pickupOrder(tenant,branch,account), unlinked = pickupOrder(tenant,branch,null);
        assertTrue(service.orders(route,auth).isEmpty());
        for (UUID id : new UUID[]{linked,unlinked}) {
            jdbc.update("""
                    UPDATE pickup_orders SET pickup_number=nextval('pickup_number_seq'),paid_at=now(),gateway_payment_id=?
                    WHERE id=?
                    ""","fixture-" + id,id);
        }
        String nextDevice = "Bearer " + service.verify(route,new VerifyRequest(
                service.request(route,new PhoneRequest(phone)).challengeId(),code)).accessToken();
        assertEquals(java.util.List.of(linked),service.orders(route,nextDevice).stream().map(order -> order.orderId()).toList());
    }

    private UUID pickupOrder(UUID tenant,UUID branch,UUID account) {
        UUID order = UUID.randomUUID();
        String hash = order.toString().replace("-","").repeat(2);
        jdbc.update("""
                INSERT INTO pickup_orders(id,tenant_id,branch_id,guest_token_hash,cart_hash,merchant_key_id,amount_paise,history_account_id)
                VALUES(?,?,?,?,?,'fixture',7500,?)
                """,order,tenant,branch,hash,hash,account);
        jdbc.update("""
                INSERT INTO pickup_items(order_id,menu_item_id,name,quantity,unit_price_paise,prep_minutes)
                VALUES(?,?,'Tea',1,7500,2)
                """,order,UUID.randomUUID());
        return order;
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
