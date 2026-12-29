package com.restaurantos.modules.pickup;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurantos.modules.pickup.PickupDto.*;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.tables.dto.PublicRestaurantDto.*;
import com.restaurantos.modules.tables.service.PublicRestaurantMenuService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class PickupPostgresTest {
    @BeforeAll static void migrate() {
        Flyway.configure().dataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test").load().migrate();
    }

    @Test void rotatesInBatchesAndRecoversHistoricalCiphertext() {
        var source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test");
        var jdbc = new JdbcTemplate(source);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var json = new ObjectMapper();
        byte[] testKey = new byte[32];
        var base64 = java.util.Base64.getEncoder();
        String previous = base64.encodeToString(testKey);
        testKey[0] = 1;
        String current = base64.encodeToString(testKey);
        String oldKey = "\"previous\":\"" + previous + "\"";
        String newKey = "\"current\":\"" + current + "\"";
        var historical = new PickupContactEncryption(json, "{" + oldKey + "}", "previous");
        var rotated = new PickupContactEncryption(json, "{" + oldKey + "," + newKey + "}", "current");
        var currentOnly = new PickupContactEncryption(json, "{" + newKey + "}", "current");
        var oldDao = new PickupDao(jdbc, historical);
        var newDao = new PickupDao(jdbc, rotated);
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tenants(id,name,slug,subdomain,service_type)
                VALUES(?,'Key rotation fixture',?,?,'SELF_SERVICE_DINE_IN')
                """, tenant, tenant.toString(), tenant.toString());
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Test','KEYS')", branch, tenant);
        var contact = new Contact("Synthetic key rotation guest", "+919876543210");
        UUID first = UUID.randomUUID(), second = UUID.randomUUID(), fresh = UUID.randomUUID();
        storeContact(oldDao, first, tenant, branch, contact);
        storeContact(oldDao, second, tenant, branch, contact);
        storeContact(newDao, fresh, tenant, branch, contact);
        String backup = storedContact(jdbc, first);
        String newWrite = storedContact(jdbc, fresh);

        assertEquals(contact, rotated.decrypt(tenant, branch, first, backup));
        assertEquals(contact, rotated.decrypt(tenant, branch, fresh, newWrite));
        assertThrows(IllegalStateException.class, () -> rotated.decrypt(UUID.randomUUID(), branch, first, backup));
        assertThrows(IllegalStateException.class, () -> new PickupContactRotation(newDao, currentOnly, "previous", "0 * * * * *"));
        assertThrows(IllegalStateException.class, () -> newDao.rotateContacts("current", 1));

        int firstBatch = tx.execute(s -> newDao.rotateContacts("previous", 1));
        int secondBatch = tx.execute(s -> newDao.rotateContacts("previous", 1));
        int completed = tx.execute(s -> newDao.rotateContacts("previous", 1));
        assertEquals(1, firstBatch);
        assertEquals(1, secondBatch);
        assertEquals(0, completed);
        assertEquals(newWrite, storedContact(jdbc, fresh));
        for (UUID id : List.of(first, second)) {
            String ciphertext = storedContact(jdbc, id);
            assertTrue(ciphertext.startsWith("v1:current:"));
            assertEquals(contact, currentOnly.decrypt(tenant, branch, id, ciphertext));
        }

        // Restore the historical copy to its original row and retain its original data scope.
        jdbc.update("UPDATE pickup_orders SET guest_contact_ciphertext=? WHERE id=?", backup, first);
        String restored = storedContact(jdbc, first);
        assertThrows(IllegalStateException.class, () -> currentOnly.decrypt(tenant, branch, first, restored));
        assertEquals(contact, rotated.decrypt(tenant, branch, first, restored));
        int recovered = tx.execute(s -> newDao.rotateContacts("previous", 1));
        assertEquals(1, recovered);
        assertEquals(contact, currentOnly.decrypt(tenant, branch, first, storedContact(jdbc, first)));
    }

    private void storeContact(PickupDao dao, UUID id, UUID tenant, UUID branch, Contact contact) {
        String token = id.toString().replace("-", "").repeat(2);
        assertTrue(dao.insert(id, tenant, branch, token, token, "test-rotation", 100, contact, null));
    }

    private String storedContact(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForObject("SELECT guest_contact_ciphertext FROM pickup_orders WHERE id=?", String.class, id);
    }

    @Test void releasesOnlyVerifiedPaymentAndAllowsPartialCollection() throws Exception {
        var source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test");
        var jdbc = new JdbcTemplate(source);
        var transactions = new DataSourceTransactionManager(source);
        var tx = new TransactionTemplate(transactions);
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), category = UUID.randomUUID();
        UUID idli = UUID.randomUUID(), chicken = UUID.randomUUID(), soldOut = UUID.randomUUID();
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain,service_type) VALUES(?,'Fixture',?,?,'SELF_SERVICE_DINE_IN')",
                tenant, tenant.toString(), tenant.toString());
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code,pickup_enabled) VALUES(?,?,'Test','P',true)", branch, tenant);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        var gateway = mock(PickupGateway.class);
        var merchant = new PickupGateway.Merchant("rzp_test_example", "test-secret", "webhook");
        when(gateway.merchant(branch)).thenReturn(merchant);
        when(gateway.validWebhook(eq(merchant), any(), eq("verified"))).thenReturn(true);
        var menus = mock(PublicRestaurantMenuService.class);
        when(menus.getMenu(tenant.toString(), branch)).thenReturn(new RestaurantMenu(
                "Fixture", tenant.toString(), List.of(), branch, "Test", List.of(
                new MenuCategory(category, "Menu", null, 0, List.of(
                        new MenuItem(idli, "Idli", null, new BigDecimal("30.00"), "VEG", 2),
                        new MenuItem(chicken, "Chicken", null, new BigDecimal("150.00"), "NON_VEG", 20),
                        new MenuItem(soldOut, "Sold out", null, new BigDecimal("20.00"), "VEG", 2, null, false))))));
        var json = new ObjectMapper();
        var encryption = new PickupContactEncryption(json, "{\"ci-key\":\""
                + java.util.Base64.getEncoder().encodeToString(new byte[32]) + "\"}", "ci-key");
        var dao = new PickupDao(jdbc, encryption);
        var access = new TenantAccessService(new com.restaurantos.modules.staff.repository.TenantAccessDao(jdbc));
        var service = new PickupService(dao, gateway, menus, access, mock(TenantFeatureAccess.class), json, transactions);
        UUID actor = UUID.randomUUID();
        Authentication auth = staff(jdbc, actor, tenant, branch, "OWNER", true);
        Authentication kitchen = staff(jdbc, UUID.randomUUID(), tenant, branch, "KITCHEN", false);
        String token = suffix + suffix;
        var request = new CheckoutRequest(List.of(new Choice(idli, 1), new Choice(chicken, 1)), "Test Guest", "+919876543210", "No chilli");
        assertThrows(ResponseStatusException.class, () -> tx.execute(s -> service.checkout(branch, token,
                new CheckoutRequest(List.of(new Choice(soldOut, 1)), "Test Guest", "+919876543210", "No chilli"))));
        assertThrows(ResponseStatusException.class, () -> tx.execute(s -> service.checkout(branch, token,
                new CheckoutRequest(request.items(), " ", request.guestPhone(), null))));
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> service.menu(UUID.randomUUID())).getStatusCode().value());
        String menuPath = "/api/v1/public/pickup/" + branch + "/menu";
        var mvc = MockMvcBuilders.standaloneSetup(new PickupController(service, new PickupRequestLimiter(), null)).build();
        mvc.perform(get(menuPath)).andExpect(status().isOk()).andExpect(jsonPath("$.data.branchId").value(branch.toString()));
        jdbc.update("UPDATE tenants SET service_type='TABLE_SERVICE' WHERE id=?", tenant);
        mvc.perform(get(menuPath)).andExpect(status().isNotFound());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> service.checkout(branch, token, request)).getStatusCode().value());
        jdbc.update("UPDATE tenants SET service_type='SELF_SERVICE_DINE_IN' WHERE id=?", tenant);
        jdbc.update("UPDATE branches SET pickup_enabled=false WHERE id=?",branch);
        assertEquals(423, assertThrows(ResponseStatusException.class,
                () -> service.menu(branch)).getStatusCode().value());
        jdbc.update("UPDATE branches SET pickup_enabled=true WHERE id=?",branch);
        var stale = new CheckoutRequest(request.items(),request.guestName(),request.guestPhone(),request.notes(),17_999L);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.checkout(branch,token,stale)).getStatusCode().value());
        verify(gateway, never()).createOrder(any(),any(),anyLong(),anyString());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM pickup_orders WHERE branch_id=?",Integer.class,branch));
        when(gateway.createOrder(eq(merchant), any(), eq(18000L), eq("INR")))
                .thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.BAD_GATEWAY));
        assertThrows(ResponseStatusException.class, () -> service.checkout(branch, token, request));
        UUID orderId = service.track(branch, token).id();
        assertEquals(18000L, jdbc.queryForObject("""
                SELECT amount_paise FROM pickup_payment_attempts WHERE order_id=? AND currency='INR'
                    AND submitted_at IS NOT NULL AND gateway_order_id IS NULL
                """, Long.class, orderId));
        assertEquals(503, assertThrows(ResponseStatusException.class,
                () -> service.checkout(branch, token, request)).getStatusCode().value());
        when(gateway.findOrder(merchant, orderId, 18000L, "INR")).thenReturn("order_" + suffix);

        Checkout checkout = service.checkout(branch, token, request);
        assertEquals(18000L, checkout.amountPaise());
        var updated = new CheckoutRequest(request.items(), "Updated Guest", request.guestPhone(), request.notes());
        assertEquals(checkout, service.checkout(branch, token, updated));
        var changedCart = new CheckoutRequest(List.of(new Choice(idli, 2)), "Updated Guest", request.guestPhone(), null);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.checkout(branch, token, changedCart)).getStatusCode().value());
        String freshToken = UUID.randomUUID().toString().replace("-", "").repeat(2);
        when(gateway.createOrder(eq(merchant), any(), eq(6000L), eq("INR"))).thenReturn("order_new" + suffix);
        assertEquals(6000L, service.checkout(branch, freshToken, changedCart).amountPaise());
        verify(gateway, times(1)).createOrder(eq(merchant), eq(orderId), eq(18000L), eq("INR"));
        verify(gateway, times(2)).findOrder(merchant, orderId, 18000L, "INR");
        var contactRow = jdbc.queryForMap("""
                SELECT guest_name,guest_phone,guest_contact_ciphertext FROM pickup_orders WHERE id=?
                """, orderId);
        assertNull(contactRow.get("guest_name"));
        assertNull(contactRow.get("guest_phone"));
        String ciphertext = (String) contactRow.get("guest_contact_ciphertext");
        assertTrue(ciphertext.startsWith("v1:ci-key:"));
        assertFalse(ciphertext.contains("Updated Guest"));
        assertFalse(ciphertext.contains(request.guestPhone()));

        var legacy = new PickupDao(jdbc, new PickupContactEncryption(json, "", ""));
        UUID legacyId = UUID.randomUUID();
        String legacyToken = UUID.randomUUID().toString().replace("-", "").repeat(2);
        var legacyContact = new Contact("Legacy Guest", request.guestPhone());
        assertTrue(legacy.insert(legacyId, tenant, branch, legacyToken, legacyToken,
                merchant.keyId(), 100, legacyContact, null));
        assertEquals("Legacy Guest", jdbc.queryForObject("SELECT guest_name FROM pickup_orders WHERE id=?",
                String.class, legacyId));
        int migrated = tx.execute(s -> dao.backfillContacts(100));
        int retried = tx.execute(s -> dao.backfillContacts(100));
        assertEquals(1, migrated);
        assertEquals(0, retried);
        assertNull(jdbc.queryForObject("SELECT guest_name FROM pickup_orders WHERE id=?", String.class, legacyId));
        assertEquals(legacyContact, encryption.decrypt(tenant, branch, legacyId, jdbc.queryForObject(
                "SELECT guest_contact_ciphertext FROM pickup_orders WHERE id=?", String.class, legacyId)));
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(s ->
                legacy.updateGuestDetails(tenant, branch, legacyId, legacyContact, null)));
        assertTrue(service.queue(tenant, branch, null, auth).isEmpty());
        assertTrue(service.orders(tenant, branch, false, auth).isEmpty());
        assertTrue(service.orders(tenant, branch, true, auth).isEmpty());
        String trackingPath = "/api/v1/public/pickup/" + branch + "/tracking";
        mvc.perform(get(trackingPath).header("X-Pickup-Token", token))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.pickupNumber").doesNotExist());
        assertThrows(ResponseStatusException.class, () -> service.webhook(branch, captured(suffix, 18000), "invalid"));
        service.webhook(branch, captured(suffix, 17999), "verified");
        service.webhook(branch, new String(captured(suffix, 18000), StandardCharsets.UTF_8)
                .replace("\"INR\"", "\"USD\"").getBytes(StandardCharsets.UTF_8), "verified");
        service.webhook(branch, captured(suffix, 17999), "verified");
        assertTrue(service.queue(tenant, branch, null, auth).isEmpty());
        assertEquals(List.of("pay_" + suffix), service.paymentReview(tenant, branch, auth).stream()
                .map(PaymentReview::paymentId).toList());
        assertThrows(ResponseStatusException.class, () -> service.paymentReview(tenant, branch, kitchen));
        assertThrows(ResponseStatusException.class, () -> service.paymentReview(UUID.randomUUID(), branch, auth));

        var payment = json.readTree(captured(suffix, 18000)).path("payload").path("payment").path("entity");
        var failedPayment = payment.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) failedPayment).put("status", "failed");
        when(gateway.orderPayments(merchant, checkout.gatewayOrderId()))
                .thenReturn(json.createArrayNode().add(failedPayment))
                .thenReturn(json.createArrayNode().add(failedPayment).add(payment));
        assertNull(service.verify(branch, token, null).paidAt());
        assertNull(service.verify(branch, token, null).paidAt());
        assertTrue(service.queue(tenant, branch, "P001", kitchen).isEmpty());
        verify(gateway, times(1)).orderPayments(merchant, checkout.gatewayOrderId());
        jdbc.update("""
                UPDATE pickup_payment_attempts SET last_reconciled_at=NOW() - INTERVAL '31 seconds' WHERE order_id=?
                """, orderId);

        // The guest device lost the callback and checks by its saved checkout token.
        var paid = service.verify(branch, token, null);
        assertTrue(service.paymentReview(tenant, branch, auth).isEmpty());
        service.webhook(branch, new String(captured(suffix, 18000), StandardCharsets.UTF_8)
                .replace("payment.captured", "payment.failed").getBytes(StandardCharsets.UTF_8), "verified");
        assertEquals(paid.pickupNumber(), service.track(branch, token).pickupNumber());
        assertNotNull(paid.pickupNumber());
        String queuePath = "/api/v1/tenants/" + tenant + "/branches/" + branch + "/pickup/queue";
        mvc.perform(get(queuePath).principal(kitchen)
                        .param("pickupNumber", "#" + paid.pickupNumber().toLowerCase(java.util.Locale.ROOT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].pickupNumber").value(paid.pickupNumber()))
                .andExpect(jsonPath("$.data[0].contact").doesNotExist())
                .andExpect(jsonPath("$.data[1]").doesNotExist());
        mvc.perform(get(queuePath).principal(kitchen).param("pickupNumber", "P9223372036854775808"))
                .andExpect(status().isBadRequest());
        long pickupNumber = Long.parseLong(paid.pickupNumber().substring(1));
        assertTrue(dao.findPaidOrder(tenant, UUID.randomUUID(), pickupNumber).isEmpty());
        mvc.perform(get(trackingPath).header("X-Pickup-Token", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(orderId.toString()))
                .andExpect(jsonPath("$.data.pickupNumber").value(paid.pickupNumber()))
                .andExpect(jsonPath("$.data.paidAt").isNotEmpty())
                .andExpect(jsonPath("$.data.amountPaise").value(18000))
                .andExpect(jsonPath("$.data.items[0].name").value("Idli"))
                .andExpect(jsonPath("$.data.items[0].unitPricePaise").value(3000))
                .andExpect(jsonPath("$.data.items[1].name").value("Chicken"))
                .andExpect(jsonPath("$.data.items[1].unitPricePaise").value(15000))
                .andExpect(jsonPath("$.data.contact").doesNotExist());
        assertNull(paid.contact());
        assertEquals("No chilli", service.queue(tenant, branch, null, auth).getFirst().notes());
        assertNull(service.queue(tenant, branch, null, auth).getFirst().contact());
        assertNull(service.orders(tenant, branch, false, kitchen).getFirst().contact());
        var denied = assertThrows(ResponseStatusException.class,
                () -> service.orders(UUID.randomUUID(), branch, false, auth));
        assertEquals(403, denied.getStatusCode().value());
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM pickup_contact_access_audit WHERE order_id=?",
                Long.class, orderId));
        assertEquals(new Contact("Updated Guest", "+919876543210"),
                tx.execute(s -> service.orders(tenant, branch, false, auth)).getFirst().contact());
        assertEquals(actor, jdbc.queryForObject("""
                SELECT actor_user_id FROM pickup_contact_access_audit WHERE order_id=? AND tenant_id=? AND branch_id=?
                """, UUID.class, orderId, tenant, branch));
        jdbc.update("UPDATE pickup_orders SET guest_contact_ciphertext='invalid' WHERE id=?", orderId);
        assertThrows(IllegalStateException.class, () -> tx.execute(s -> service.orders(tenant, branch, false, auth)));
        assertNull(service.track(branch, token).contact());
        assertNull(service.queue(tenant, branch, null, auth).getFirst().contact());
        jdbc.update("UPDATE pickup_orders SET guest_contact_ciphertext=? WHERE id=?", ciphertext, orderId);
        service.webhook(branch, captured(suffix, 18000), "verified");
        assertEquals(paid.pickupNumber(), service.track(branch, token).pickupNumber());
        assertEquals(1, service.queue(tenant, branch, null, auth).size());
        assertEquals(List.of(paid.id()), service.orders(tenant, branch, false, auth).stream().map(Order::id).toList());
        assertTrue(service.orders(tenant, branch, true, auth).isEmpty());
        UUID readyItem = paid.items().getFirst().id();
        UUID slowItem = paid.items().getLast().id();
        assertThrows(ResponseStatusException.class, () -> service.advance(tenant, branch, readyItem, "COLLECTED", auth));
        assertThrows(ResponseStatusException.class, () -> service.advance(UUID.randomUUID(), branch, readyItem, "READY", auth));
        service.advance(tenant, branch, readyItem, "READY", auth);
        service.advance(tenant, branch, readyItem, "READY", auth);
        assertEquals(List.of(paid.pickupNumber()), service.board(branch));
        var handoff = new java.util.concurrent.CyclicBarrier(2);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var results = executor.<Void>invokeAll(List.of(
                    () -> { handoff.await(); service.advance(tenant, branch, readyItem, "COLLECTED", auth); return null; },
                    () -> { handoff.await(); service.advance(tenant, branch, readyItem, "COLLECTED", kitchen); return null; }));
            for (var result : results) result.get();
        }
        assertThrows(ResponseStatusException.class, () -> service.advance(tenant, branch, readyItem, "READY", auth));
        assertTrue(service.board(branch).isEmpty());
        assertEquals(List.of("COLLECTED", "PREPARING"), service.track(branch, token).items().stream().map(Item::status).toList());
        service.advance(tenant, branch, slowItem, "READY", auth);
        service.advance(tenant, branch, slowItem, "COLLECTED", auth);
        mvc.perform(get(trackingPath).header("X-Pickup-Token", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.pickupNumber").value(paid.pickupNumber()))
                .andExpect(jsonPath("$.data.items[0].status").value("COLLECTED"))
                .andExpect(jsonPath("$.data.items[1].status").value("COLLECTED"))
                .andExpect(jsonPath("$.data.amountPaise").value(18000));
        assertTrue(service.queue(tenant, branch, null, auth).isEmpty());
        var collected = service.queue(tenant, branch, Long.toString(pickupNumber), kitchen).getFirst();
        assertEquals(paid.id(), collected.id());
        assertTrue(collected.items().stream().allMatch(item -> item.status().equals("COLLECTED")));
        assertTrue(service.orders(tenant, branch, false, auth).isEmpty());
        assertEquals(List.of(paid.id()), service.orders(tenant, branch, true, auth).stream().map(Order::id).toList());
        assertNull(service.orders(tenant, branch, true, kitchen).getFirst().contact());
    }

    @Test void onlyOneConcurrentCheckoutCanReserveTheLastUseAndReceiptMatchesTheCapture() throws Exception {
        var source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test");
        var jdbc = new JdbcTemplate(source);
        var json = new ObjectMapper();
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), promo = UUID.randomUUID(), dish = UUID.randomUUID();
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain,service_type) VALUES(?,'Coupon fixture',?,?,'SELF_SERVICE_DINE_IN')",
                tenant, tenant.toString(), tenant.toString());
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code,pickup_enabled) VALUES(?,?,'Counter','C',true)", branch, tenant);
        jdbc.update("""
                INSERT INTO restaurant_promotions(id,tenant_id,branch_id,code,discount_type,discount_value,minimum_order_amount,
                    starts_at,ends_at,usage_limit,max_discount)
                VALUES(?,?,?,'LASTONE','PERCENT',20,100,now()-interval '1 hour',now()+interval '1 hour',1,25)
                """, promo,tenant,branch);
        var gateway = mock(PickupGateway.class);
        var merchant = new PickupGateway.Merchant("rzp_test_fixture","test-secret","webhook");
        when(gateway.merchant(branch)).thenReturn(merchant);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        when(gateway.createOrder(eq(merchant),any(),eq(12500L),eq("INR"))).thenReturn("order_"+suffix);
        when(gateway.validWebhook(eq(merchant),any(),eq("verified"))).thenReturn(true);
        var menus = mock(PublicRestaurantMenuService.class);
        when(menus.getMenu(tenant.toString(),branch)).thenReturn(new RestaurantMenu("Fixture",tenant.toString(),
                List.of(),branch,"Counter",List.of(new MenuCategory(UUID.randomUUID(),"Menu",null,0,
                        List.of(new MenuItem(dish,"Meal",null,new BigDecimal("150.00"),"VEG",5))))));
        var dao = new PickupDao(jdbc,new PickupContactEncryption(json,"",""));
        var service = new PickupService(dao,gateway,menus,mock(TenantAccessService.class),mock(TenantFeatureAccess.class),
                json,new DataSourceTransactionManager(source));
        var items = List.of(new Choice(dish,1));
        var discounted = new CheckoutRequest(items,"Guest","+919876543210",null,12500L,"lastone");
        assertEquals(new Quote(15000,2500,12500,"LASTONE"),service.quote(branch,discounted,null));
        assertEquals(new Quote(15000,0,15000,null),
                service.quote(branch,new CheckoutRequest(items,"Guest","+919876543210",null),null));
        jdbc.update("UPDATE restaurant_promotions SET customer_eligibility='RETURNING' WHERE id=?",promo);
        assertEquals(400,assertThrows(ResponseStatusException.class,()->service.quote(branch,discounted,null)).getStatusCode().value());
        jdbc.update("UPDATE restaurant_promotions SET customer_eligibility='ALL',starts_at=now()-interval '2 hours',ends_at=now()-interval '1 hour' WHERE id=?",promo);
        assertEquals(409,assertThrows(ResponseStatusException.class,()->service.quote(branch,discounted,null)).getStatusCode().value());
        jdbc.update("UPDATE restaurant_promotions SET ends_at=now()+interval '1 hour' WHERE id=?",promo);
        assertEquals(0,jdbc.queryForObject("SELECT usage_count FROM restaurant_promotions WHERE id=?",Integer.class,promo));

        String one = "ab".repeat(32), two = "cd".repeat(32);
        var start = new java.util.concurrent.CyclicBarrier(2);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var results = executor.<Integer>invokeAll(List.of(
                    () -> attemptCouponCheckout(service,branch,one,discounted,start),
                    () -> attemptCouponCheckout(service,branch,two,discounted,start)));
            assertEquals(List.of(200,409),List.of(results.get(0).get(),results.get(1).get()).stream().sorted().toList());
            String winner = results.get(0).get() == 200 ? one : two;
            assertEquals(12500,service.checkout(branch,winner,discounted).amountPaise());
            verify(gateway,times(1)).createOrder(eq(merchant),any(),eq(12500L),eq("INR"));
            assertEquals(1,jdbc.queryForObject("SELECT usage_count FROM restaurant_promotions WHERE id=?",Integer.class,promo));
            service.webhook(branch,captured(suffix,15000),"verified");
            assertNull(service.track(branch,winner).pickupNumber());
            service.webhook(branch,captured(suffix,12500),"verified");
            service.webhook(branch,captured(suffix,12500),"verified");
            var receipt = service.track(branch,winner);
            assertNotNull(receipt.pickupNumber());
            assertEquals("LASTONE",receipt.couponCode());
            assertEquals(2500,receipt.discountPaise());
            assertEquals(12500,receipt.amountPaise());
            assertEquals(receipt.amountPaise()+receipt.discountPaise(),
                    receipt.items().stream().mapToLong(item->item.quantity()*item.unitPricePaise()).sum());
            assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM pickup_promotion_reservations WHERE promotion_id=?",Integer.class,promo));
        }

        // GST added on top is charged through the gateway and invoiced once, when the payment is captured.
        UUID owner = UUID.randomUUID();
        jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Owner',?,'disabled')",owner,owner+"@example.invalid");
        jdbc.update("""
                INSERT INTO gst_profiles(id,tenant_id,branch_id,scheme,gstin,legal_name,address,rate,prices_include_tax,invoice_prefix,created_by)
                VALUES(gen_random_uuid(),?,?,'REGULAR','27AAPFU0939F1ZV','Fixture','Pune',5,false,'PK',?)
                """,tenant,branch,owner);
        assertEquals(0,new BigDecimal("5").compareTo(service.menu(branch).gstExtraRate()));
        var plain = new CheckoutRequest(items,"Guest","+919876543210",null,15000L);
        assertEquals(new Quote(15000,0,15750,null,750),service.quote(branch,plain,null));
        String taxed = "ef".repeat(32), taxedSuffix = "tax" + suffix;
        assertEquals(409,assertThrows(ResponseStatusException.class,()->service.checkout(branch,taxed,plain)).getStatusCode().value());
        when(gateway.createOrder(eq(merchant),any(),eq(15750L),eq("INR"))).thenReturn("order_"+taxedSuffix);
        service.checkout(branch,taxed,new CheckoutRequest(items,"Guest","+919876543210",null,15750L));
        for (int delivery = 0; delivery < 2; delivery++) service.webhook(branch,captured(taxedSuffix,15750),"verified");
        assertEquals(750,service.track(branch,taxed).gstPaise());
        assertEquals("15000|375|375|15750",jdbc.queryForObject("""
                SELECT concat_ws('|',taxable_paise,cgst_paise,sgst_paise,total_paise) FROM gst_invoices WHERE tenant_id=?
                """,String.class,tenant));
    }

    @Test void pickupReceiptAndFeedbackShareTheSameExpiryAndAccessScope() throws Exception {
        var source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test");
        var jdbc = new JdbcTemplate(source);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), other = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        String token = UUID.randomUUID().toString().replace("-", "").repeat(2);
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain,service_type) VALUES(?,'Fixture',?,?,'SELF_SERVICE_DINE_IN')",
                tenant, tenant.toString(), tenant.toString());
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Main','M'),(?,?,'Other','O')",
                branch,tenant,other,tenant);
        jdbc.update("""
                INSERT INTO pickup_orders(id,tenant_id,branch_id,guest_token_hash,cart_hash,merchant_key_id,amount_paise)
                VALUES(?,?,?,?,?,'fixture',3000)
                """,order,tenant,branch,hashReceiptToken(token),hashReceiptToken(token));
        jdbc.update("""
                INSERT INTO pickup_items(order_id,menu_item_id,name,quantity,unit_price_paise,prep_minutes)
                VALUES (?,?,'Idli',1,3000,2)
                """,order,UUID.randomUUID());
        var dao = new com.restaurantos.modules.orders.repository.BillReceiptDao(jdbc);
        var service = new com.restaurantos.modules.orders.service.impl.BillReceiptServiceImpl(dao,
                new com.restaurantos.modules.orders.service.impl.BillReceiptRenderer(),null,"https://example.invalid",2);
        var receipts = new com.restaurantos.modules.orders.BillReceiptController(service,null);
        var feedback = new com.restaurantos.modules.growth.repository.GuestFeedbackDao(jdbc);
        assertEquals(404,assertThrows(ResponseStatusException.class,()->tx.execute(status->receipts.issuePickup(branch,token))).getStatusCode().value());
        jdbc.update("""
                UPDATE pickup_orders SET paid_at=now(),pickup_number=nextval('pickup_number_seq'),gateway_payment_id=? WHERE id=?
                ""","fixture-"+order,order);
        assertEquals(404,assertThrows(ResponseStatusException.class,()->tx.execute(status->receipts.issuePickup(other,token))).getStatusCode().value());
        var link=tx.execute(status->receipts.issuePickup(branch,token));
        assertEquals("no-store",link.getHeaders().getCacheControl());
        var result=link.getBody().data();
        assertTrue(result.expiresAt().isAfter(java.time.Instant.now().plusSeconds(7100)));
        assertTrue(result.expiresAt().isBefore(java.time.Instant.now().plusSeconds(7300)));
        String shared=result.url().substring(result.url().lastIndexOf('/')+1,result.url().length()-4);
        String hash=hashReceiptToken(shared);
        assertFalse(feedback.submit(hash,5,"Too early"));
        var download=receipts.download(shared);
        assertEquals("no-store",download.getHeaders().getCacheControl());
        assertEquals("no-referrer",download.getHeaders().getFirst("Referrer-Policy"));
        try(var pdf=org.apache.pdfbox.Loader.loadPDF(download.getBody())) {
            String printed=new org.apache.pdfbox.text.PDFTextStripper().getText(pdf);
            assertTrue(printed.contains("Idli"));
            assertTrue(printed.contains("TOTAL PAID: INR 30.00"));
        }
        jdbc.update("UPDATE pickup_items SET status='COLLECTED' WHERE order_id=?",order);
        assertTrue(feedback.submit(hash,5,"All collected"));
        assertTrue(feedback.submit(hash,1,"Duplicate"));
        assertEquals("All collected",jdbc.queryForObject("SELECT comment FROM customer_feedback WHERE pickup_order_id=?",String.class,order));
        jdbc.update("UPDATE bill_receipt_links SET expires_at=now()-interval '1 second' WHERE pickup_order_id=?",order);
        assertEquals(404,assertThrows(ResponseStatusException.class,()->receipts.download(shared)).getStatusCode().value());
        assertFalse(feedback.submit(hash,3,"Expired"));
    }

    private static String hashReceiptToken(String token) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8)));
    }

    private Integer attemptCouponCheckout(PickupService service,UUID branch,String token,CheckoutRequest request,
                                          java.util.concurrent.CyclicBarrier start) throws Exception {
        start.await(5,java.util.concurrent.TimeUnit.SECONDS);
        try {
            service.checkout(branch,token,request);
            return 200;
        } catch (ResponseStatusException error) {
            return error.getStatusCode().value();
        }
    }

    private Authentication staff(JdbcTemplate jdbc, UUID user, UUID tenant, UUID branch, String role, boolean contact) {
        UUID membership = UUID.randomUUID(), roleId = UUID.randomUUID();
        jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,?,?,'fixture')",
                user, role, user + "@example.test");
        jdbc.update("INSERT INTO tenant_users(id,tenant_id,user_id) VALUES(?,?,?)", membership, tenant, user);
        jdbc.update("INSERT INTO branch_users(tenant_id,branch_id,tenant_user_id) VALUES(?,?,?)", tenant, branch, membership);
        jdbc.update("INSERT INTO roles(id,tenant_id,role_key,display_name) VALUES(?,?,?,?)", roleId, tenant, role, role);
        jdbc.update("""
                INSERT INTO role_permissions(role_id,permission_id)
                SELECT ?,id FROM permissions WHERE permission_key IN ('orders:read','kitchen:operate')
                    OR (? AND permission_key IN ('pickup:contact:read','payments:read'))
                """, roleId, contact);
        jdbc.update("INSERT INTO user_roles(tenant_id,tenant_user_id,role_id,branch_id) VALUES(?,?,?,?)",
                tenant, membership, roleId, contact ? null : branch);
        return new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(user, null, List.of());
    }

    private byte[] captured(String suffix, long amount) {
        return ("""
                {"event":"payment.captured","payload":{"payment":{"entity":{
                  "id":"pay_%s","order_id":"order_%s","status":"captured","currency":"INR","amount":%d
                }}}}
                """).formatted(suffix, suffix, amount).getBytes(StandardCharsets.UTF_8);
    }
}
