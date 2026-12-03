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
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class PickupPostgresTest {
    @BeforeAll static void migrate() {
        Flyway.configure().dataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test").load().migrate();
    }

    @Test void releasesOnlyVerifiedPaymentAndAllowsPartialCollection() {
        var source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test");
        var jdbc = new JdbcTemplate(source);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), category = UUID.randomUUID();
        UUID idli = UUID.randomUUID(), chicken = UUID.randomUUID(), soldOut = UUID.randomUUID();
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain,service_type) VALUES(?,'Fixture',?,?,'SELF_SERVICE_DINE_IN')",
                tenant, tenant.toString(), tenant.toString());
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code,pickup_enabled) VALUES(?,?,'Test','P',true)", branch, tenant);
        String suffix = UUID.randomUUID().toString().replace("-", "");
        var gateway = mock(PickupGateway.class);
        var merchant = new PickupGateway.Merchant("rzp_test_example", "test-secret", "webhook");
        when(gateway.merchant(branch)).thenReturn(merchant);
        when(gateway.createOrder(eq(merchant), any(), eq(18000L))).thenReturn("order_" + suffix);
        when(gateway.validWebhook(eq(merchant), any(), eq("verified"))).thenReturn(true);
        var menus = mock(PublicRestaurantMenuService.class);
        when(menus.getMenu(tenant.toString(), branch)).thenReturn(new RestaurantMenu(
                "Fixture", tenant.toString(), List.of(), branch, "Test", List.of(
                new MenuCategory(category, "Menu", null, 0, List.of(
                        new MenuItem(idli, "Idli", null, new BigDecimal("30.00"), "VEG", 2),
                        new MenuItem(chicken, "Chicken", null, new BigDecimal("150.00"), "NON_VEG", 20),
                        new MenuItem(soldOut, "Sold out", null, new BigDecimal("20.00"), "VEG", 2, null, false))))));
        var service = new PickupService(new PickupDao(jdbc), gateway, menus, mock(TenantAccessService.class),
                mock(TenantFeatureAccess.class), new ObjectMapper());
        Authentication auth = mock(Authentication.class);
        String token = suffix + suffix;
        var request = new CheckoutRequest(List.of(new Choice(idli, 1), new Choice(chicken, 1)), "Test Guest", "+919876543210", "No chilli");
        assertThrows(ResponseStatusException.class, () -> tx.execute(s -> service.checkout(branch, token,
                new CheckoutRequest(List.of(new Choice(soldOut, 1)), "Test Guest", "+919876543210", "No chilli"))));
        assertThrows(ResponseStatusException.class, () -> tx.execute(s -> service.checkout(branch, token,
                new CheckoutRequest(request.items(), " ", request.guestPhone(), null))));
        Checkout checkout = tx.execute(s -> service.checkout(branch, token, request));
        assertEquals(18000L, checkout.amountPaise());
        assertEquals(checkout, tx.execute(s -> service.checkout(branch, token, request)));
        verify(gateway, times(1)).createOrder(eq(merchant), any(), eq(18000L));
        assertTrue(service.queue(tenant, branch, auth).isEmpty());
        assertTrue(service.orders(tenant, branch, false, auth).isEmpty());
        assertTrue(service.orders(tenant, branch, true, auth).isEmpty());
        assertNull(service.track(branch, token).pickupNumber());
        assertThrows(ResponseStatusException.class, () -> service.webhook(branch, captured(suffix, 18000), "invalid"));
        service.webhook(branch, captured(suffix, 17999), "verified");
        assertTrue(service.queue(tenant, branch, auth).isEmpty());

        service.webhook(branch, captured(suffix, 18000), "verified");
        var paid = service.track(branch, token);
        assertNotNull(paid.pickupNumber());
        assertNull(paid.contact());
        assertEquals("No chilli", service.queue(tenant, branch, auth).getFirst().notes());
        assertNull(service.queue(tenant, branch, auth).getFirst().contact());
        assertEquals(new Contact("Test Guest", "+919876543210"),
                service.orders(tenant, branch, false, auth).getFirst().contact());
        service.webhook(branch, captured(suffix, 18000), "verified");
        assertEquals(paid.pickupNumber(), service.track(branch, token).pickupNumber());
        assertEquals(1, service.queue(tenant, branch, auth).size());
        assertEquals(List.of(paid.id()), service.orders(tenant, branch, false, auth).stream().map(Order::id).toList());
        assertTrue(service.orders(tenant, branch, true, auth).isEmpty());
        UUID readyItem = paid.items().getFirst().id();
        UUID slowItem = paid.items().getLast().id();
        assertThrows(ResponseStatusException.class, () -> service.advance(tenant, branch, readyItem, "COLLECTED", auth));
        assertThrows(ResponseStatusException.class, () -> service.advance(UUID.randomUUID(), branch, readyItem, "READY", auth));
        service.advance(tenant, branch, readyItem, "READY", auth);
        assertEquals(List.of(paid.pickupNumber()), service.board(branch));
        service.advance(tenant, branch, readyItem, "COLLECTED", auth);
        assertTrue(service.board(branch).isEmpty());
        assertEquals(List.of("COLLECTED", "PREPARING"), service.track(branch, token).items().stream().map(Item::status).toList());
        service.advance(tenant, branch, slowItem, "READY", auth);
        service.advance(tenant, branch, slowItem, "COLLECTED", auth);
        assertTrue(service.queue(tenant, branch, auth).isEmpty());
        assertTrue(service.orders(tenant, branch, false, auth).isEmpty());
        assertEquals(List.of(paid.id()), service.orders(tenant, branch, true, auth).stream().map(Order::id).toList());
    }

    private byte[] captured(String suffix, long amount) {
        return ("""
                {"event":"payment.captured","payload":{"payment":{"entity":{
                  "id":"pay_%s","order_id":"order_%s","status":"captured","currency":"INR","amount":%d
                }}}}
                """).formatted(suffix, suffix, amount).getBytes(StandardCharsets.UTF_8);
    }
}
