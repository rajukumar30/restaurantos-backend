package com.restaurantos.modules.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurantos.modules.dining.repository.DiningDao;
import com.restaurantos.modules.dining.service.DiningSessionService;
import com.restaurantos.modules.orders.CheckoutController;
import com.restaurantos.modules.orders.dto.CheckoutDto.Detail;
import com.restaurantos.modules.orders.dto.CheckoutDto.Scope;
import com.restaurantos.modules.orders.service.CheckoutService;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.realtime.service.RealtimeEventPublisher;
import com.restaurantos.modules.service.repository.ServiceRequestDao;
import com.restaurantos.modules.service.service.impl.ServiceRequestServiceImpl;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.tables.PublicRestaurantController;
import com.restaurantos.modules.tables.repository.PublicRestaurantMenuDao;
import com.restaurantos.modules.tables.service.impl.PublicRestaurantMenuServiceImpl;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.security.crypto.password.PasswordEncoder;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static com.restaurantos.modules.service.RestaurantServiceType.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class RestaurantServiceTypePostgresTest {
    @BeforeAll static void migrate() {
        Flyway.configure().dataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test").load().migrate();
    }

    @Test void oneServiceTypeAppliesToEveryBranchAndChangingPreservesActiveOrders() {
        var source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test");
        var jdbc = new JdbcTemplate(source);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var service = new RestaurantServiceTypeService(new RestaurantServiceTypeDao(jdbc));
        UUID tenant = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID(), table = UUID.randomUUID();
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain) VALUES(?,'Fixture',?,?)", tenant, tenant.toString(), tenant.toString());
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'First','F'),(?,?,'Second','S')",
                first, tenant, second, tenant);
        jdbc.update("INSERT INTO restaurant_tables(id,tenant_id,branch_id,table_number,display_name,qr_token) VALUES(?,?,?,'04','Table 04',?)",
                table, tenant, second, table.toString());
        assertEquals(TABLE_SERVICE, service.current(tenant));
        assertThrows(DataIntegrityViolationException.class, () -> pickup(jdbc, tenant, first, UUID.randomUUID()));

        UUID visit = UUID.randomUUID();
        insertVisit(jdbc, tenant, second, table, visit);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> tx.execute(s -> service.change(tenant, SELF_SERVICE_DINE_IN))).getStatusCode().value());
        jdbc.update("UPDATE table_visits SET status='CLOSED',closed_at=now() WHERE id=?", visit);

        assertEquals(SELF_SERVICE_DINE_IN, tx.execute(s -> service.change(tenant, SELF_SERVICE_DINE_IN)));
        assertThrows(DataIntegrityViolationException.class, () -> insertVisit(jdbc, tenant, second, table, UUID.randomUUID()));
        UUID pending = UUID.randomUUID();
        pickup(jdbc, tenant, first, pending);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> tx.execute(s -> service.change(tenant, TABLE_SERVICE))).getStatusCode().value());
        jdbc.update("""
                UPDATE pickup_orders SET paid_at=now(), gateway_payment_id=?, pickup_number=nextval('pickup_number_seq')
                WHERE id=?
                """, "pay_" + pending, pending);
        jdbc.update("""
                INSERT INTO pickup_items(order_id,menu_item_id,name,quantity,unit_price_paise,prep_minutes,status)
                VALUES (?,?,'Idli',1,3000,2,'READY')
                """, pending, UUID.randomUUID());
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> tx.execute(s -> service.change(tenant, TABLE_SERVICE))).getStatusCode().value());
        jdbc.update("UPDATE pickup_items SET status='COLLECTED' WHERE order_id=?", pending);
        assertEquals(TABLE_SERVICE, tx.execute(s -> service.change(tenant, TABLE_SERVICE)));
    }

    @Test void routesPublicRequestsAndBillsByRestaurantModeAndVerifiedVisit() throws Exception {
        var source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test");
        var jdbc = new JdbcTemplate(source);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), table = UUID.randomUUID();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        String slug = tenant.toString(), qr = table.toString();
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain) VALUES(?,'Mode fixture',?,?)", tenant, slug, slug);
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Main','M')", branch, tenant);
        jdbc.update("INSERT INTO restaurant_tables(id,tenant_id,branch_id,table_number,display_name,qr_token) VALUES(?,?,?,'04','Table 04',?)",
                table, tenant, branch, qr);
        insertVisit(jdbc, tenant, branch, table, first);
        String firstToken = createSession(jdbc, first);
        var features = mock(TenantFeatureAccess.class);
        when(features.enabled(tenant, "SERVICE_REQUESTS")).thenReturn(true);
        var access = mock(TenantAccessService.class);
        var dining = new DiningSessionService(new DiningDao(jdbc), access, features, mock(PasswordEncoder.class));
        var requests = new ServiceRequestServiceImpl(new ServiceRequestDao(jdbc), access, features,
                mock(RealtimeEventPublisher.class));
        var checkout = mock(CheckoutService.class);
        when(checkout.guestVisit(new Scope(tenant, branch, table, first))).thenReturn(new Detail(null, List.of()));
        var mvc = MockMvcBuilders.standaloneSetup(new ServiceRequestController(requests, dining),
                new CheckoutController(checkout, dining),
                new PublicRestaurantController(new PublicRestaurantMenuServiceImpl(new PublicRestaurantMenuDao(jdbc, new ObjectMapper())))).build();

        String publicQr = "/api/v1/public/qr/" + qr;
        String requestPath = publicQr + "/service-requests";
        String bill = publicQr + "/visit/bill";
        String publicMenu = "/api/v1/public/restaurants/" + slug + "/menu";
        String staff = "/api/v1/tenants/" + tenant + "/service-requests";
        String water = "{\"type\":\"WATER\"}";
        mvc.perform(get(publicMenu)).andExpect(status().isOk()).andExpect(jsonPath("$.data.serviceType").value("TABLE_SERVICE"));
        mvc.perform(get(requestPath + "/availability")).andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
        mvc.perform(post(requestPath).contentType(MediaType.APPLICATION_JSON).content(water)).andExpect(status().isForbidden());
        mvc.perform(get(bill)).andExpect(status().isForbidden());
        mvc.perform(get(bill).header("X-Dining-Session", firstToken)).andExpect(status().isOk());
        mvc.perform(post(requestPath).header("X-Dining-Session", firstToken)
                .contentType(MediaType.APPLICATION_JSON).content(water)).andExpect(status().isOk());
        UUID request = jdbc.queryForObject("SELECT id FROM service_requests WHERE visit_id=?", UUID.class, first);
        mvc.perform(get(staff).param("branchId", branch.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(request.toString()));

        jdbc.update("UPDATE table_visits SET status='CLOSED',closed_at=now() WHERE id=?", first);
        insertVisit(jdbc, tenant, branch, table, second);
        String secondToken = createSession(jdbc, second);
        mvc.perform(get(bill).header("X-Dining-Session", firstToken)).andExpect(status().isForbidden());
        mvc.perform(get(requestPath).header("X-Dining-Session", secondToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(patch(requestPath + "/" + request + "/cancel").header("X-Dining-Session", secondToken))
                .andExpect(status().isConflict());
        mvc.perform(post(requestPath).header("X-Dining-Session", secondToken)
                .contentType(MediaType.APPLICATION_JSON).content(water)).andExpect(status().isOk());
        mvc.perform(get(staff).param("branchId", branch.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(org.hamcrest.Matchers.not(request.toString())));

        jdbc.update("UPDATE table_visits SET status='PAID' WHERE id=?", second);
        var mode = new RestaurantServiceTypeService(new RestaurantServiceTypeDao(jdbc));
        assertEquals(SELF_SERVICE_DINE_IN, tx.execute(s -> mode.change(tenant, SELF_SERVICE_DINE_IN)));
        mvc.perform(get(publicMenu)).andExpect(status().isOk()).andExpect(jsonPath("$.data.serviceType").value("SELF_SERVICE_DINE_IN"));
        mvc.perform(get(requestPath + "/availability")).andExpect(status().isNotFound());
        mvc.perform(get(requestPath).header("X-Dining-Session", secondToken)).andExpect(status().isForbidden());
        mvc.perform(get(bill).header("X-Dining-Session", secondToken)).andExpect(status().isForbidden());
        mvc.perform(get(staff).param("branchId", branch.toString())).andExpect(status().isNotFound());
    }

    private String createSession(JdbcTemplate jdbc, UUID visit) throws Exception {
        String token = UUID.randomUUID().toString().replace("-", "").repeat(2);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        new DiningDao(jdbc).insert(UUID.randomUUID(), visit, hash, java.time.Instant.now().plusSeconds(120));
        return token;
    }

    private void insertVisit(JdbcTemplate jdbc, UUID tenant, UUID branch, UUID table, UUID visit) {
        jdbc.update("INSERT INTO table_visits(id,tenant_id,branch_id,table_id,bill_number) VALUES(?,?,?,?,?)",
                visit, tenant, branch, table, visit.toString());
    }

    private void pickup(JdbcTemplate jdbc, UUID tenant, UUID branch, UUID order) {
        String key = order.toString().replace("-", "").repeat(2);
        jdbc.update("""
                INSERT INTO pickup_orders(id,tenant_id,branch_id,guest_token_hash,cart_hash,merchant_key_id,amount_paise)
                VALUES(?,?,?,?,?,'rzp_test_fixture',3000)
                """, order, tenant, branch, key, key);
    }
}
