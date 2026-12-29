package com.restaurantos.modules.gst;

import com.restaurantos.modules.gst.GstDto.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class GstDao {
    /** GST financial years follow Indian time, whatever time zone a branch displays. */
    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final String PROFILE = """
            g.id AS profile_id,g.scheme,g.gstin,g.legal_name,g.address,g.rate,g.prices_include_tax,g.invoice_prefix
            """;
    private final JdbcTemplate jdbc;

    public GstDao(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static Profile profile(ResultSet r) throws SQLException {
        return new Profile(r.getObject("profile_id", UUID.class), Scheme.valueOf(r.getString("scheme")), r.getString("gstin"),
                r.getString("legal_name"), r.getString("address"), r.getBigDecimal("rate"),
                r.getBoolean("prices_include_tax"), r.getString("invoice_prefix"));
    }

    private Optional<Profile> profile(String from, Object... args) {
        return jdbc.query("SELECT " + PROFILE + from, (r, i) -> profile(r), args).stream().findFirst();
    }

    public Optional<Profile> active(UUID tenant, UUID branch) {
        return profile("FROM gst_profiles g WHERE g.tenant_id=? AND g.branch_id=? AND g.active", tenant, branch);
    }

    Optional<Profile> latest(UUID tenant, UUID branch) {
        return profile("""
                FROM gst_profiles g WHERE g.tenant_id=? AND g.branch_id=? ORDER BY g.active DESC,g.created_at DESC LIMIT 1
                """, tenant, branch);
    }

    public Optional<Profile> forVisit(UUID tenant, UUID visit) {
        return profile("FROM table_visits v JOIN gst_profiles g ON g.id=v.gst_profile_id WHERE v.tenant_id=? AND v.id=?",
                tenant, visit);
    }

    void lockBranch(UUID tenant, UUID branch) {
        jdbc.query("SELECT id FROM branches WHERE tenant_id=? AND id=? FOR NO KEY UPDATE", (r, i) -> 0, tenant, branch);
    }

    void deactivate(UUID tenant, UUID branch) {
        jdbc.update("UPDATE gst_profiles SET active=FALSE WHERE tenant_id=? AND branch_id=? AND active", tenant, branch);
    }

    void insert(UUID tenant, UUID branch, UUID actor, Profile p) {
        jdbc.update("""
                INSERT INTO gst_profiles(id,tenant_id,branch_id,scheme,gstin,legal_name,address,rate,prices_include_tax,
                    invoice_prefix,created_by) VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """, p.id(), tenant, branch, p.scheme().name(), p.gstin(), p.legalName(), p.address(), p.rate(),
                p.pricesIncludeTax(), p.invoicePrefix(), actor);
    }

    /** The first order decides the visit's GST details, so a later settings change cannot alter a running bill. */
    public void attachToVisit(UUID tenant, UUID branch, UUID visit, UUID firstOrder) {
        jdbc.update("""
                UPDATE table_visits SET gst_profile_id=g.id FROM gst_profiles g
                WHERE table_visits.id=? AND table_visits.tenant_id=? AND table_visits.branch_id=? AND gst_profile_id IS NULL
                    AND g.tenant_id=table_visits.tenant_id AND g.branch_id=table_visits.branch_id AND g.active
                    AND NOT EXISTS(SELECT 1 FROM restaurant_orders o WHERE o.table_visit_id=table_visits.id AND o.id<>?)
                """, visit, tenant, branch, firstOrder);
    }

    public Optional<BillGst> bill(UUID tenant, UUID visit) {
        var invoice = visitInvoice(tenant, visit);
        if (invoice.isPresent()) {
            return Optional.of(BillGst.of(invoice.get().profile(), invoice.get().amounts(), true, invoice.get().number()));
        }
        return forVisit(tenant, visit).map(p -> {
            var sums = orderSums(tenant, visit);
            var untaxed = p.taxAdded() ? GstAmounts.added(sums.untaxed(), p.rate()) : new GstAmounts(0, 0, 0);
            long added = sums.added() + untaxed.tax();
            return BillGst.of(p, p.split(sums.total() + untaxed.tax(), added), untaxed.tax() == 0, null);
        });
    }

    private record Sums(long total, long added, long untaxed) {}

    private Sums orderSums(UUID tenant, UUID visit) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(total_amount),0),COALESCE(SUM(gst_tax),0),
                    COALESCE(SUM(total_amount) FILTER(WHERE gst_tax IS NULL),0)
                FROM restaurant_orders WHERE tenant_id=? AND table_visit_id=? AND status<>'CANCELLED'
                """, (r, i) -> new Sums(GstAmounts.paise(r.getBigDecimal(1)), GstAmounts.paise(r.getBigDecimal(2)),
                GstAmounts.paise(r.getBigDecimal(3))), tenant, visit);
    }

    public Optional<Invoice> visitInvoice(UUID tenant, UUID visit) { return invoice("i.visit_id", tenant, visit); }
    public Optional<Invoice> pickupInvoice(UUID tenant, UUID order) { return invoice("i.pickup_order_id", tenant, order); }

    private Optional<Invoice> invoice(String key, UUID tenant, UUID id) {
        return jdbc.query("SELECT i.*," + PROFILE + " FROM gst_invoices i JOIN gst_profiles g ON g.id=i.profile_id "
                + "WHERE i.tenant_id=? AND " + key + "=?", (r, n) -> new Invoice(r.getString("invoice_number"),
                r.getTimestamp("issued_at").toInstant(), profile(r), new GstAmounts(r.getLong("taxable_paise"),
                r.getLong("cgst_paise"), r.getLong("sgst_paise"))), tenant, id).stream().findFirst();
    }

    /** Call last, in the transaction that settles the bill: the series stays locked until commit, so numbers have no gaps. */
    public void issueForVisit(UUID tenant, UUID branch, UUID visit) {
        forVisit(tenant, visit).filter(p -> visitInvoice(tenant, visit).isEmpty()).ifPresent(p -> {
            var sums = orderSums(tenant, visit);
            issue(tenant, branch, p, visit, null, p.split(sums.total(), sums.added()));
        });
    }

    public void issueForPickup(UUID tenant, UUID branch, UUID order, long total, long added) {
        profile("FROM pickup_orders o JOIN gst_profiles g ON g.id=o.gst_profile_id WHERE o.tenant_id=? AND o.id=?",
                tenant, order).ifPresent(p -> issue(tenant, branch, p, null, order, p.split(total, added)));
    }

    private void issue(UUID tenant, UUID branch, Profile p, UUID visit, UUID pickup, GstAmounts amounts) {
        Instant now = Instant.now();
        String year = financialYear(now);
        int next = jdbc.queryForObject("""
                INSERT INTO gst_invoice_series(tenant_id,gstin,financial_year,prefix,last_number) VALUES(?,?,?,?,1)
                ON CONFLICT(tenant_id,gstin,financial_year,prefix)
                    DO UPDATE SET last_number=gst_invoice_series.last_number+1
                RETURNING last_number
                """, Integer.class, tenant, p.gstin(), year, p.invoicePrefix());
        jdbc.update("""
                INSERT INTO gst_invoices(tenant_id,branch_id,profile_id,visit_id,pickup_order_id,gstin,invoice_number,issued_at,
                    taxable_paise,cgst_paise,sgst_paise,total_paise) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                """, tenant, branch, p.id(), visit, pickup, p.gstin(),
                p.invoicePrefix() + "/" + year + "/" + "%06d".formatted(next), Timestamp.from(now),
                amounts.taxable(), amounts.cgst(), amounts.sgst(), amounts.total());
    }

    /** April to March: 2627 for the year that starts in April 2026. */
    static String financialYear(Instant at) {
        LocalDate date = LocalDate.ofInstant(at, INDIA);
        int start = date.getMonthValue() >= 4 ? date.getYear() : date.getYear() - 1;
        return "%02d%02d".formatted(start % 100, (start + 1) % 100);
    }

    List<RegisterRow> register(UUID tenant, UUID branch, Instant from, Instant to, int limit) {
        return jdbc.query("""
                SELECT i.*,g.scheme,g.rate,
                    COALESCE(v.bill_number,'P'||lpad(o.pickup_number::text,greatest(3,length(o.pickup_number::text)),'0')) AS reference,
                    (SELECT COALESCE(SUM(r.amount_paise),0) FROM branch_refunds r
                     WHERE r.tenant_id=i.tenant_id AND r.branch_id=i.branch_id AND r.status='COMPLETED'
                        AND ((r.payment_source='PICKUP' AND r.payment_id=i.pickup_order_id)
                          OR (r.payment_source='TABLE' AND r.payment_id IN (SELECT p.id FROM table_bill_payments p
                              WHERE p.tenant_id=i.tenant_id AND p.visit_id=i.visit_id)))) AS refunded
                FROM gst_invoices i JOIN gst_profiles g ON g.id=i.profile_id
                LEFT JOIN table_visits v ON v.id=i.visit_id LEFT JOIN pickup_orders o ON o.id=i.pickup_order_id
                WHERE i.tenant_id=? AND i.branch_id=? AND i.issued_at>=? AND i.issued_at<?
                ORDER BY i.issued_at,i.invoice_number LIMIT ?
                """, (r, n) -> new RegisterRow(r.getString("invoice_number"), r.getTimestamp("issued_at").toInstant(),
                r.getString("gstin"), Scheme.valueOf(r.getString("scheme")), r.getBigDecimal("rate"), r.getString("reference"),
                r.getLong("taxable_paise"), r.getLong("cgst_paise"), r.getLong("sgst_paise"), r.getLong("total_paise"),
                r.getLong("refunded")), tenant, branch, Timestamp.from(from), Timestamp.from(to), limit);
    }
}
