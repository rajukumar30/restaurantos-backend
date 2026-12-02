package com.restaurantos.modules.service;

import java.util.UUID;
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
