package com.restaurantos.modules.gst;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.restaurantos.modules.gst.GstDto.*;
import com.restaurantos.modules.orders.dto.CheckoutDto.*;
import com.restaurantos.modules.orders.dto.OrderDto.*;
import com.restaurantos.modules.orders.entity.QrTable;
import com.restaurantos.modules.orders.repository.*;
import com.restaurantos.modules.orders.service.VisitBillingAccess;
import com.restaurantos.modules.orders.service.impl.*;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.realtime.service.RealtimeEventPublisher;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.staff.repository.StaffBillingDao;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class GstPostgresTest {
    private static final String GSTIN = "27AAPFU0939F1ZV";
    private final UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), actor = UUID.randomUUID(), dish = UUID.randomUUID();
    private final Authentication auth = mock(Authentication.class);
    private final TenantAccessService access = mock(TenantAccessService.class);
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private CheckoutServiceImpl checkout;
    private OrderPlacementServiceImpl placement;
    private GstService gst;
    private String year;

    @BeforeAll static void migrate() {
        Flyway.configure().dataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test").load().migrate();
    }

    @BeforeEach void setup() {
        var source = new DriverManagerDataSource(System.getenv("ORVILO_TEST_DATABASE"), "orvilo", "test");
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var billing = mock(StaffBillingDao.class);
        when(access.requirePermission(auth, tenant, branch, "payments:read")).thenReturn(actor);
        when(access.hasTenantWidePermission(auth, tenant, "staff:manage")).thenReturn(true);
        when(billing.cashier(tenant, branch, actor)).thenReturn(true);
        var features = mock(TenantFeatureAccess.class);
        var events = mock(RealtimeEventPublisher.class);
        checkout = new CheckoutServiceImpl(new CheckoutDao(jdbc), new VisitBillingAccess(access, billing, features), access, features, events);
        placement = new OrderPlacementServiceImpl(new OrderPlacementDao(jdbc), features, events);
        gst = new GstService(new GstDao(jdbc), access);
        year = GstDao.financialYear(Instant.now());
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain) VALUES(?,'Fixture',?,?)", tenant, tenant.toString(), tenant.toString());
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Test','A')", branch, tenant);
        jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Fixture',?,'disabled')", actor, actor + "@example.invalid");
        UUID category = UUID.randomUUID();
        jdbc.update("INSERT INTO menu_categories(id,tenant_id,name) VALUES(?,?,'Menu')", category, tenant);
        jdbc.update("INSERT INTO menu_items(id,tenant_id,category_id,name,base_price) VALUES(?,?,?,'Dosa',99.99)", dish, tenant, category);
        jdbc.update("INSERT INTO branch_menu_items(tenant_id,branch_id,menu_item_id) VALUES(?,?,?)", tenant, branch, dish);
    }

    private Update details(Scheme scheme, String rate, boolean included) {
        return new Update(true, scheme, " 27aapfu0939f1zv", "Fixture Foods LLP", "1 Test Road, Pune", new BigDecimal(rate), included, "kr");
    }
    private void save(Update update) { tx.executeWithoutResult(s -> gst.update(tenant, branch, update, auth)); }

    private String table() {
        String qr = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO restaurant_tables(id,tenant_id,branch_id,table_number,display_name,qr_token) VALUES(?,?,?,?,'Table',?)",
                UUID.randomUUID(), tenant, branch, qr.substring(0, 20), qr);
        return qr;
    }
    private OrderReceipt order(String qr, int quantity) {
        var request = new PlaceOrderRequest(List.of(new OrderLineRequest(dish, quantity)), "Guest", "+919000000001", null, null);
        return tx.execute(s -> placement.place(qr, request, null));
    }
    private UUID visit(OrderReceipt order) {
        return jdbc.queryForObject("SELECT table_visit_id FROM restaurant_orders WHERE id=?", UUID.class, order.orderId());
    }
    private void serve(UUID visit) { jdbc.update("UPDATE restaurant_orders SET status='SERVED' WHERE table_visit_id=?", visit); }
    private Detail begin(UUID visit) { return tx.execute(s -> checkout.change(tenant, branch, visit, true, auth)); }
    private Detail pay(UUID visit, String amount) {
        return tx.execute(s -> checkout.confirm(tenant, visit, new Confirm(branch, UUID.randomUUID(), new BigDecimal(amount), "CASH", null), auth));
    }
    private static void money(String expected, BigDecimal actual) { assertEquals(new BigDecimal(expected), actual); }

    @Test void nothingChangesUntilGstIsSwitchedOn() {
        UUID visit = visit(order(table(), 1));
        serve(visit);
        assertNull(begin(visit).gst());
        assertNull(pay(visit, "99.99").gst());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM gst_invoices WHERE tenant_id=?", Integer.class, tenant));
    }

    @Test void taxIsAddedAfterTheCouponAndReversedWhenCheckoutReopens() throws Exception {
        save(details(Scheme.REGULAR, "5", false));
        jdbc.update("""
                INSERT INTO restaurant_promotions(id,tenant_id,branch_id,code,discount_type,discount_value,starts_at,ends_at,public_offer)
                VALUES(gen_random_uuid(),?,?,'SAVE','FIXED',50,now()-interval '1 day',now()+interval '1 day',true)
                """, tenant, branch);
        String qr = table();
        UUID visit = visit(order(qr, 1));
        order(qr, 2);
        serve(visit);
        var open = tx.execute(s -> checkout.detail(tenant, branch, visit, auth));
        money("299.97", open.bill().total());
        assertFalse(open.gst().applied());
        money("314.97", open.gst().payable());

        for (int attempt = 0; attempt < 2; attempt++) {
            var pending = tx.execute(s -> checkout.beginWithCoupon(tenant, visit, new CouponRequest(branch, "SAVE"), auth));
            // 249.97 + 6.25 + 6.25
            money("262.47", pending.bill().due());
            assertTrue(pending.gst().applied());
            money("249.97", pending.gst().taxable());
            var reopened = tx.execute(s -> checkout.change(tenant, branch, visit, false, auth));
            money("299.97", reopened.bill().due());
        }
        tx.execute(s -> checkout.beginWithCoupon(tenant, visit, new CouponRequest(branch, "SAVE"), auth));
        var key = new Confirm(branch, UUID.randomUUID(), new BigDecimal("262.47"), "CASH", null);
        for (int retry = 0; retry < 2; retry++) {
            var paid = tx.execute(s -> checkout.confirm(tenant, visit, key, auth));
            assertEquals("KR/" + year + "/000001", paid.gst().invoiceNumber());
        }

        // Changing the details later must not alter an issued invoice.
        save(new Update(true, Scheme.REGULAR, GSTIN, "New Name", "Elsewhere", new BigDecimal("18"), false, "ZZ"));
        var dao = new BillReceiptDao(jdbc);
        var receipt = new BillReceiptDao.ReceiptData(visit, "BILL-9", "Table", tenant, branch);
        var service = new BillReceiptServiceImpl(spy(dao), new BillReceiptRenderer(), null, "https://example.com", 48);
        String token = "a1".repeat(32);
        jdbc.update("DELETE FROM bill_receipt_links WHERE token_hash=encode(sha256(convert_to(?,'UTF8')),'hex')", token);
        jdbc.update("INSERT INTO bill_receipt_links(token_hash,tenant_id,visit_id,expires_at) VALUES(encode(sha256(convert_to(?,'UTF8')),'hex'),?,?,now()+interval '1 hour')",
                token, tenant, visit);
        var download = service.download(token);
        assertEquals("KR/" + year + "/000001", download.billNumber());
        try (var pdf = Loader.loadPDF(download.pdf())) {
            String text = new PDFTextStripper().getText(pdf);
            for (String part : List.of("TAX INVOICE", "Fixture Foods LLP", GSTIN, "Maharashtra", "996331", "Coupon SAVE",
                    "Taxable value: INR 249.97", "CGST @ 2.5%: INR 6.25", "SGST @ 2.5%: INR 6.25", "TOTAL PAID: INR 262.47")) {
                assertTrue(text.contains(part), part + " missing from\n" + text);
            }
        }
        assertNotNull(dao.invoice(receipt));
        var month = YearMonth.now(GstDao.INDIA);
        jdbc.update("""
                INSERT INTO branch_refunds(id,tenant_id,branch_id,payment_source,payment_id,channel,amount_paise,reason,status,reference,
                    requested_by,updated_by,completed_at) VALUES(gen_random_uuid(),?,?,'TABLE',?,'CASH',1000,'OTHER','COMPLETED','r1',?,?,now())
                """, tenant, branch, key.paymentKey(), actor, actor);
        var register = tx.execute(s -> gst.register(tenant, branch, month, auth));
        assertEquals(1, register.invoices().size());
        assertEquals(24_997, register.taxablePaise());
        assertEquals(26_247, register.totalPaise());
        assertEquals(1_000, register.refundedPaise());
        assertTrue(tx.execute(s -> gst.register(tenant, branch, month.minusMonths(1), auth)).invoices().isEmpty());
        // Sales reports count the food value, not the tax collected for the government.
        money("249.97", new com.restaurantos.modules.dashboard.repository.DashboardDao(jdbc).fetch(tenant, branch).summary().revenueToday());
    }

    @Test void inclusivePricesAndCompositionKeepTheMenuTotal() {
        save(details(Scheme.REGULAR, "5", true));
        UUID visit = visit(order(table(), 1));
        // This visit keeps the details that applied when its first order was placed.
        save(new Update(true, Scheme.COMPOSITION, GSTIN, "Fixture Foods LLP", "Pune", null, false, "KR"));
        serve(visit);
        begin(visit);
        var paid = pay(visit, "99.99").gst();
        money("95.23", paid.taxable());
        money("2.38", paid.cgst());
        money("99.99", paid.payable());

        UUID second = visit(order(table(), 1));
        serve(second);
        begin(second);
        var supply = pay(second, "99.99").gst();
        assertEquals(Scheme.COMPOSITION, supply.scheme());
        money("0.00", supply.cgst());
        assertEquals("KR/" + year + "/000002", supply.invoiceNumber());
    }

    @Test void prepaidOrdersCollectTaxUpFrontAndShareOneInvoice() {
        save(details(Scheme.REGULAR, "5", false));
        new CheckoutDao(jdbc).merchant(tenant, branch, new Merchant(null, null, true));
        String qr = table();
        var first = order(qr, 1);
        money("104.99", first.totalAmount());
        UUID visit = visit(first);
        var second = order(qr, 2);
        for (var round : List.of(first, second)) {
            tx.execute(s -> checkout.confirmRound(tenant, visit, round.orderId(),
                    new Confirm(branch, UUID.randomUUID(), round.totalAmount(), "CASH", null), auth));
        }
        serve(visit);
        var done = tx.execute(s -> checkout.finishPaidVisit(tenant, branch, visit, auth));
        assertEquals("PAID", done.bill().status());
        assertEquals("KR/" + year + "/000001", done.gst().invoiceNumber());
        money("299.97", done.gst().taxable());
        assertEquals(done.bill().paid(), done.gst().payable());
        assertEquals(done.gst().cgst(), done.gst().sgst());
    }

    @Test void simultaneousPaymentsGetConsecutiveNumbersAndAFailureLeavesNoGap() throws Exception {
        save(details(Scheme.REGULAR, "5", false));
        var visits = new ArrayList<UUID>();
        for (int i = 0; i < 6; i++) {
            UUID visit = visit(order(table(), 1));
            serve(visit);
            begin(visit);
            visits.add(visit);
        }
        UUID abandoned = visits.removeFirst();
        tx.executeWithoutResult(s -> {
            checkout.confirm(tenant, abandoned, new Confirm(branch, UUID.randomUUID(), new BigDecimal("104.99"), "CASH", null), auth);
            s.setRollbackOnly();
        });
        try (var pool = Executors.newFixedThreadPool(5)) {
            for (var result : pool.invokeAll(visits.stream().<Callable<Detail>>map(v -> () -> pay(v, "104.99")).toList())) result.get();
        }
        assertEquals(List.of(1, 2, 3, 4, 5), jdbc.queryForList(
                "SELECT right(invoice_number,6)::int FROM gst_invoices WHERE tenant_id=? ORDER BY 1", Integer.class, tenant));
    }

    @Test void rejectsWrongDetailsAndNonOwnersAndCanBeSwitchedOff() {
        save(details(Scheme.REGULAR, "5", false));
        for (var bad : List.of(
                new Update(true, Scheme.REGULAR, "27AAPFU0939F1ZW", "A", "B", new BigDecimal("5"), false, "KR"),
                new Update(true, Scheme.REGULAR, GSTIN, "A", "B", new BigDecimal("12"), false, "KR"),
                new Update(true, Scheme.REGULAR, GSTIN, "A", "B", new BigDecimal("5"), false, "TOO/")
        )) assertEquals(400, assertThrows(ResponseStatusException.class, () -> save(bad)).getStatusCode().value());
        assertTrue(tx.execute(s -> gst.settings(tenant, branch, auth)).enabled());

        save(new Update(false, null, null, null, null, null, false, null));
        var off = tx.execute(s -> gst.settings(tenant, branch, auth));
        assertFalse(off.enabled());
        assertEquals(GSTIN, off.profile().gstin());
        assertNull(tx.execute(s -> checkout.detail(tenant, branch, visit(order(table(), 1)), auth)).gst());

        when(access.hasTenantWidePermission(auth, tenant, "staff:manage")).thenReturn(false);
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> gst.settings(tenant, branch, auth)).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> gst.register(tenant, branch, YearMonth.now(), auth)).getStatusCode().value());
    }
}
