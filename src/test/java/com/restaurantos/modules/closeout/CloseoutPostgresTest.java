package com.restaurantos.modules.closeout;

import com.restaurantos.modules.closeout.CloseoutDto.*;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.staff.repository.StaffBillingDao;
import com.restaurantos.modules.staff.repository.TenantAccessDao;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class CloseoutPostgresTest {
    @BeforeAll
    static void migrate() {
        Flyway.configure().dataSource(System.getenv("ORVILO_TEST_DATABASE"),"orvilo","test").load().migrate();
    }

    @Test
    void reconcilesBranchSalesDiscountsAndOneCompletedPartialRefund() {
        var source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"),"orvilo","test");
        var jdbc = new JdbcTemplate(source);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var service = new CloseoutService(new CloseoutDao(new NamedParameterJdbcTemplate(source)),
                new TenantAccessService(new TenantAccessDao(jdbc)),new StaffBillingDao(jdbc));
        UUID tenant=UUID.randomUUID(), branch=UUID.randomUUID(), otherBranch=UUID.randomUUID(), actor=UUID.randomUUID();
        UUID pickup=UUID.randomUUID(), tableTenant=UUID.randomUUID(), tableBranch=UUID.randomUUID();
        jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Fixture',?,'disabled')",actor,actor+"@example.invalid");
        grantCashier(jdbc,tenant,branch,actor,"SELF_SERVICE_DINE_IN");
        grantCashier(jdbc,tableTenant,tableBranch,actor,"TABLE_SERVICE");
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Other','B')",otherBranch,tenant);
        var auth = new UsernamePasswordAuthenticationToken(actor,null);
        addPickup(jdbc,pickup,tenant,branch,12_000);
        addPickup(jdbc,UUID.randomUUID(),tenant,otherBranch,20_000);
        addCashVisit(jdbc,tableTenant,tableBranch,actor);
        Instant now=Instant.now(), from=now.minusSeconds(300), to=now.plusSeconds(300);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> service.report(tenant,otherBranch,from,to,0,0,auth)).getStatusCode().value());
        Report before = service.report(tenant,branch,from,to,0,0,auth);
        assertEquals(new Totals(12_000,0,12_000,0,0,0,0,0),before.totals());
        assertEquals(1,before.payments().size());
        assertEquals(new Totals(11_000,1_000,0,10_000,0,0,0,0),
                service.report(tableTenant,tableBranch,from,to,0,0,auth).totals());

        UUID id = UUID.randomUUID();
        var request = new RequestRefund(id,Source.PICKUP,pickup,2_000,Reason.ORDER_ISSUE);
        assertEquals(Status.REQUESTED, tx.execute(s -> service.request(tenant,branch,request,auth)).status());
        assertEquals(id,tx.execute(s -> service.request(tenant,branch,request,auth)).id());
        var excess = new RequestRefund(UUID.randomUUID(),Source.PICKUP,pickup,10_001,Reason.CUSTOMER_REQUEST);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> tx.execute(s -> service.request(tenant,branch,excess,auth))).getStatusCode().value());
        assertEquals(1,service.report(tenant,branch,from,to,0,0,auth).totals().pendingRefunds());
        var processing = new UpdateRefund(Status.PROCESSING,"refund-fixture",null);
        assertEquals(Status.PROCESSING, tx.execute(s -> service.update(tenant,branch,id,processing,auth)).status());
        var completed = new UpdateRefund(Status.COMPLETED,null,now.truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
        assertEquals(Status.COMPLETED, tx.execute(s -> service.update(tenant,branch,id,completed,auth)).status());
        assertEquals(Status.COMPLETED, tx.execute(s -> service.update(tenant,branch,id,completed,auth)).status());
        var observation = new RecordObservation(from,to,12_000L,0L,2_000L,0L,"shift-fixture");
        tx.executeWithoutResult(s -> service.record(tenant,branch,observation,auth));

        Report after = service.report(tenant,branch,from,to,0,0,auth);
        assertEquals(new Totals(12_000,0,12_000,0,2_000,0,0,0),after.totals());
        assertEquals("shift-fixture",after.observation().reference());
        assertEquals(after.totals().electronicRefundsPaise(),after.observation().electronicRefundsPaise());
        assertEquals(1,after.refunds().size());
    }

    @Test
    void cashierCanFollowDelayedCaptureAndReviewDuplicatesWithoutChangingSales() {
        var source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"),"orvilo","test");
        var jdbc = new JdbcTemplate(source);
        var service = new CloseoutService(new CloseoutDao(new NamedParameterJdbcTemplate(source)),
                new TenantAccessService(new TenantAccessDao(jdbc)),new StaffBillingDao(jdbc));
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), otherBranch = UUID.randomUUID();
        UUID cashier = UUID.randomUUID(), kitchen = UUID.randomUUID(), checkout = UUID.randomUUID();
        jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Cashier',?,'disabled'),(?,'Kitchen',?,'disabled')",
                cashier,cashier+"@example.invalid",kitchen,kitchen+"@example.invalid");
        grantCashier(jdbc,tenant,branch,cashier,"SELF_SERVICE_DINE_IN");
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Other','B')",otherBranch,tenant);
        grantBranchRole(jdbc,tenant,branch,kitchen,"KITCHEN");
        var auth = new UsernamePasswordAuthenticationToken(cashier,null);
        var kitchenAuth = new UsernamePasswordAuthenticationToken(kitchen,null);
        String suffix = checkout.toString().replace("-","");
        String order = "order_" + suffix;
        jdbc.update("""
                INSERT INTO pickup_orders(id,tenant_id,branch_id,guest_token_hash,cart_hash,merchant_key_id,
                    amount_paise,gateway_order_id) VALUES(?,?,?,?,?,'fixture',12000,?)
                """,checkout,tenant,branch,suffix.repeat(2),suffix.repeat(2),order);
        jdbc.update("""
                INSERT INTO pickup_payment_attempts(order_id,amount_paise,currency,submitted_at,gateway_order_id)
                VALUES(?,12000,'INR',NOW(),?)
                """,checkout,order);
        Instant now = Instant.now(), from = now.minusSeconds(300), to = now.plusSeconds(300);
        Report pending = service.report(tenant,branch,from,to,0,0,auth);
        assertEquals(0,pending.totals().electronicPaise());
        assertTrue(pending.payments().isEmpty());
        assertEquals(List.of(order),pending.unconfirmedCheckouts().stream().map(UnconfirmedCheckout::gatewayOrderId).toList());
        assertEquals(403,assertThrows(ResponseStatusException.class,
                () -> service.report(tenant,branch,from,to,0,0,kitchenAuth)).getStatusCode().value());

        String payment = "pay_" + suffix;
        long pickup = jdbc.queryForObject("""
                UPDATE pickup_orders SET paid_at=NOW(),gateway_payment_id=?,pickup_number=nextval('pickup_number_seq')
                WHERE id=? RETURNING pickup_number
                """,Long.class,payment,checkout);
        String duplicate = "pay_dup" + suffix;
        String wrongAmount = "pay_wrong" + suffix;
        jdbc.update("""
                INSERT INTO pickup_capture_checks(branch_id,gateway_payment_id,gateway_order_id,amount_paise,currency,matched)
                VALUES(?,?,?,12000,'INR',TRUE),(?,?,?,12000,'INR',FALSE),
                    (?,?,?,11999,'INR',FALSE),(?,?,?,12000,'INR',FALSE)
                """,branch,payment,order,branch,duplicate,order,branch,wrongAmount,order,
                otherBranch,"pay_other"+suffix,order);
        Report after = service.report(tenant,branch,from,to,0,0,auth);
        assertTrue(after.unconfirmedCheckouts().isEmpty());
        assertEquals(12_000,after.totals().electronicPaise());
        assertEquals(2,after.totals().unmatchedCaptures());
        assertEquals(1,after.payments().size());
        assertEquals("P%03d".formatted(pickup),after.payments().getFirst().orderReference());
        assertEquals(payment,after.payments().getFirst().paymentReference());
        assertEquals(List.of(duplicate),after.unmatchedCaptures().stream().filter(UnmatchedCapture::possibleDuplicate)
                .map(UnmatchedCapture::gatewayPaymentId).toList());
        assertEquals(List.of(wrongAmount),after.unmatchedCaptures().stream().filter(row -> !row.possibleDuplicate())
                .map(UnmatchedCapture::gatewayPaymentId).toList());
    }

    private void grantCashier(JdbcTemplate jdbc, UUID tenant, UUID branch, UUID actor, String mode) {
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain,service_type) VALUES(?,'Fixture',?,?,?)",tenant,tenant.toString(),tenant.toString(),mode);
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Main','A')",branch,tenant);
        grantBranchRole(jdbc,tenant,branch,actor,"CASHIER");
    }

    private void grantBranchRole(JdbcTemplate jdbc, UUID tenant, UUID branch, UUID actor, String roleKey) {
        UUID membership=UUID.randomUUID(), role=UUID.randomUUID();
        jdbc.update("INSERT INTO tenant_users(id,tenant_id,user_id) VALUES(?,?,?)",membership,tenant,actor);
        jdbc.update("INSERT INTO branch_users(tenant_id,branch_id,tenant_user_id) VALUES(?,?,?)",tenant,branch,membership);
        jdbc.update("INSERT INTO roles(id,tenant_id,role_key,display_name) VALUES(?,?,?,?)",role,tenant,roleKey,roleKey);
        jdbc.update("INSERT INTO role_permissions(role_id,permission_id) SELECT ?,id FROM permissions WHERE permission_key='payments:read'",role);
        jdbc.update("INSERT INTO user_roles(tenant_id,tenant_user_id,role_id,branch_id) VALUES(?,?,?,?)",tenant,membership,role,branch);
    }

    private void addPickup(JdbcTemplate jdbc, UUID id, UUID tenant, UUID branch, long amount) {
        String hash = id.toString().replace("-","").repeat(2);
        jdbc.update("""
                INSERT INTO pickup_orders(id,tenant_id,branch_id,guest_token_hash,cart_hash,merchant_key_id,
                    amount_paise,gateway_payment_id,pickup_number,paid_at)
                VALUES(?,?,?,?,?,'fixture',?,?,nextval('pickup_number_seq'),NOW())
                """,id,tenant,branch,hash,hash,amount,"pay_"+hash);
    }

    private void addCashVisit(JdbcTemplate jdbc, UUID tenant, UUID branch, UUID actor) {
        UUID table=UUID.randomUUID(), visit=UUID.randomUUID(), offer=UUID.randomUUID();
        jdbc.update("INSERT INTO restaurant_tables(id,tenant_id,branch_id,table_number,display_name,qr_token) VALUES(?,?,?,'1','Table',?)",
                table,tenant,branch,table.toString());
        jdbc.update("INSERT INTO table_visits(id,tenant_id,branch_id,table_id,bill_number,status) VALUES(?,?,?,?,?,'PAID')",
                visit,tenant,branch,table,visit.toString());
        jdbc.update("""
                INSERT INTO table_bill_payments(id,tenant_id,visit_id,provider,amount,status,confirmed_at)
                VALUES(gen_random_uuid(),?,?,'MANUAL_CASH',100,'PAID',NOW())
                """,tenant,visit);
        jdbc.update("""
                INSERT INTO restaurant_promotions(id,tenant_id,branch_id,code,discount_type,discount_value,starts_at,ends_at)
                VALUES(?,?,?,'FIXTURE','FIXED',10,NOW()-INTERVAL '1 day',NOW()+INTERVAL '1 day')
                """,offer,tenant,branch);
        jdbc.update("""
                INSERT INTO checkout_promotion_redemptions(tenant_id,branch_id,visit_id,promotion_id,code,subtotal,
                    discount,status,actor_id,resolved_at) VALUES(?,?,?,?,'FIXTURE',110,10,'REDEEMED',?,NOW())
                """,tenant,branch,visit,offer,actor);
    }
}
