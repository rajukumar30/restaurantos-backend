package com.restaurantos.modules.closeout;

import com.restaurantos.modules.closeout.CloseoutDto.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class CloseoutDao {
    private static final int PAGE_SIZE = 50;

    private static final String TABLE = """
            SELECT 'TABLE' AS source,p.id,v.bill_number AS order_reference,p.provider_order_id AS payment_reference,
                CASE WHEN p.provider='MANUAL_CASH' THEN 'CASH' ELSE 'ELECTRONIC' END AS channel,
                (p.amount*100)::bigint AS amount,p.confirmed_at,v.id AS visit_id
            FROM table_bill_payments p JOIN table_visits v ON v.id=p.visit_id AND v.tenant_id=p.tenant_id
            WHERE p.tenant_id=:tenant AND v.branch_id=:branch AND p.status='PAID'
                AND p.currency='INR' AND p.amount>0 AND p.confirmed_at IS NOT NULL
            """;
    private static final String PICKUP = """
            SELECT 'PICKUP' AS source,p.id,'P'||lpad(p.pickup_number::text,
                greatest(3,length(p.pickup_number::text)),'0') AS order_reference,
                p.gateway_payment_id AS payment_reference,'ELECTRONIC' AS channel,p.amount_paise AS amount,
                p.paid_at AS confirmed_at,NULL::uuid AS visit_id
            FROM pickup_orders p WHERE p.tenant_id=:tenant AND p.branch_id=:branch
                AND p.paid_at IS NOT NULL AND p.currency='INR'
            """;
    private static final String COUNTER = """
            SELECT 'COUNTER' AS source,p.id,o.order_number AS order_reference,p.reference AS payment_reference,
                CASE WHEN p.method='CASH' THEN 'CASH' ELSE 'ELECTRONIC' END AS channel,
                (p.amount*100)::bigint AS amount,p.created_at AS confirmed_at,NULL::uuid AS visit_id
            FROM restaurant_order_payments p JOIN restaurant_orders o ON o.id=p.order_id
                AND o.tenant_id=p.tenant_id AND o.branch_id=p.branch_id
            WHERE p.tenant_id=:tenant AND p.branch_id=:branch AND o.table_visit_id IS NULL
            """;
    private static final String CAPTURED = """
            WITH captured AS (
            """ + TABLE + " AND p.confirmed_at>=:from AND p.confirmed_at<:to UNION ALL " +
            PICKUP + " AND p.paid_at>=:from AND p.paid_at<:to UNION ALL " +
            COUNTER + " AND p.created_at>=:from AND p.created_at<:to) ";

    private final NamedParameterJdbcTemplate jdbc;

    CloseoutDao(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    List<Payment> payments(UUID tenant, UUID branch, Instant from, Instant to, int page) {
        return jdbc.query(CAPTURED + """
                SELECT * FROM captured ORDER BY confirmed_at DESC, source, id LIMIT :limit OFFSET :offset
                """, page(shift(tenant, branch, from, to), page), (r, row) -> payment(r));
    }

    Payment lockPayment(UUID tenant, UUID branch, Source source, UUID id) {
        String query = switch (source) {
            case TABLE -> TABLE;
            case PICKUP -> PICKUP;
            case COUNTER -> COUNTER;
        };
        return jdbc.query(query + " AND p.id=:id FOR UPDATE OF p",
                scope(tenant, branch).addValue("id", id), (r, row) -> payment(r)).stream().findFirst().orElse(null);
    }

    Refund findRefund(UUID tenant, UUID branch, UUID id, boolean lock) {
        return jdbc.query("SELECT * FROM branch_refunds WHERE tenant_id=:tenant AND branch_id=:branch AND id=:id"
                        + (lock ? " FOR UPDATE" : ""), scope(tenant, branch).addValue("id", id), refundRow)
                .stream().findFirst().orElse(null);
    }

    long reservedForPayment(UUID tenant, UUID branch, Payment payment) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(amount_paise),0) FROM branch_refunds
                WHERE tenant_id=:tenant AND branch_id=:branch AND payment_source=:source AND payment_id=:payment
                    AND status<>'FAILED'
                """, scope(tenant, branch).addValue("source", payment.source().name())
                .addValue("payment", payment.id()), Long.class);
    }

    void insertRefund(UUID tenant, UUID branch, UUID actor, RequestRefund request, Payment payment) {
        jdbc.update("""
                INSERT INTO branch_refunds(id,tenant_id,branch_id,payment_source,payment_id,channel,amount_paise,
                    reason,status,requested_by,updated_by)
                VALUES(:id,:tenant,:branch,:source,:payment,:channel,:amount,:reason,'REQUESTED',:actor,:actor)
                """, scope(tenant, branch).addValue("id", request.id()).addValue("source", payment.source().name())
                .addValue("payment", payment.id()).addValue("channel", payment.channel())
                .addValue("amount", request.amountPaise()).addValue("reason", request.reason().name())
                .addValue("actor", actor));
    }

    void updateRefund(UUID tenant, UUID branch, UUID actor, UUID id, Status status, String reference, Instant completedAt) {
        jdbc.update("""
                UPDATE branch_refunds SET status=:status, reference=:reference, updated_by=:actor, updated_at=NOW(),
                    completed_at=:completed
                WHERE tenant_id=:tenant AND branch_id=:branch AND id=:id
                """, scope(tenant, branch).addValue("id", id).addValue("status", status.name())
                .addValue("reference", reference).addValue("actor", actor)
                .addValue("completed", completedAt == null ? null : completedAt.atOffset(ZoneOffset.UTC),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE));
    }

    List<Refund> refunds(UUID tenant, UUID branch, Instant from, Instant to, int page) {
        return jdbc.query("""
                SELECT * FROM branch_refunds
                WHERE tenant_id=:tenant AND branch_id=:branch AND (
                    (updated_at>=:from AND updated_at<:to)
                    OR (completed_at>=:from AND completed_at<:to)
                    OR (requested_at<:to AND status IN ('REQUESTED','PROCESSING')))
                ORDER BY CASE WHEN status IN ('REQUESTED','PROCESSING') THEN 0 ELSE 1 END, updated_at DESC,id
                LIMIT :limit OFFSET :offset
                """, page(shift(tenant, branch, from, to), page), refundRow);
    }

    Totals totals(UUID tenant, UUID branch, Instant from, Instant to) {
        return jdbc.queryForObject(CAPTURED + """
                , sales AS (
                    SELECT COALESCE(SUM(amount) FILTER (WHERE channel='ELECTRONIC'),0) AS electronic,
                        COALESCE(SUM(amount) FILTER (WHERE channel='CASH'),0) AS cash FROM captured
                ), discounts AS (
                    SELECT COALESCE(SUM(amount),0) AS amount FROM (
                        SELECT d.discount*100 AS amount FROM checkout_promotion_redemptions d
                        WHERE d.tenant_id=:tenant AND d.branch_id=:branch AND d.status='REDEEMED'
                            AND EXISTS (SELECT 1 FROM captured c WHERE c.visit_id=d.visit_id)
                        UNION ALL
                        SELECT r.discount_paise FROM pickup_promotion_reservations r
                        JOIN captured c ON c.source='PICKUP' AND c.id=r.order_id
                    ) lines
                ), refunds AS (
                    SELECT COALESCE(SUM(amount_paise) FILTER (WHERE channel='ELECTRONIC'
                            AND completed_at>=:from AND completed_at<:to),0) AS electronic,
                        COALESCE(SUM(amount_paise) FILTER (WHERE channel='CASH'
                            AND completed_at>=:from AND completed_at<:to),0) AS cash,
                        COUNT(*) FILTER (WHERE status IN ('REQUESTED','PROCESSING') AND requested_at<:to) AS pending
                    FROM branch_refunds WHERE tenant_id=:tenant AND branch_id=:branch
                )
                SELECT s.electronic+s.cash+d.amount,d.amount,s.electronic,s.cash,r.electronic,r.cash,r.pending,
                    (SELECT COUNT(*) FROM pickup_capture_checks WHERE branch_id=:branch AND NOT matched
                        AND observed_at>=:from AND observed_at<:to)
                FROM sales s CROSS JOIN discounts d CROSS JOIN refunds r
                """, shift(tenant, branch, from, to), (r, row) -> new Totals(r.getLong(1),r.getLong(2),r.getLong(3),
                r.getLong(4),r.getLong(5),r.getLong(6),r.getLong(7),r.getLong(8)));
    }

    Observation observation(UUID tenant, UUID branch, Instant from, Instant to) {
        return jdbc.query("""
                SELECT * FROM branch_closeout_observations
                WHERE tenant_id=:tenant AND branch_id=:branch AND starts_at=:from AND ends_at=:to
                ORDER BY recorded_at DESC,id DESC LIMIT 1
                """, shift(tenant, branch, from, to), (r, row) -> new Observation(r.getLong("electronic_paise"),
                r.getLong("cash_paise"),r.getLong("electronic_refunds_paise"),r.getLong("cash_refunds_paise"),
                r.getString("reference"),time(r,"recorded_at"))).stream().findFirst().orElse(null);
    }

    void recordObservation(UUID tenant, UUID branch, UUID actor, RecordObservation request) {
        jdbc.update("""
                INSERT INTO branch_closeout_observations(id,tenant_id,branch_id,starts_at,ends_at,electronic_paise,cash_paise,
                    electronic_refunds_paise,cash_refunds_paise,reference,recorded_by)
                VALUES(:id,:tenant,:branch,:from,:to,:electronic,:cash,:electronicRefunds,:cashRefunds,:reference,:actor)
                """, shift(tenant, branch, request.from(), request.to()).addValue("id", UUID.randomUUID())
                .addValue("electronic", request.electronicPaise()).addValue("cash", request.cashPaise())
                .addValue("electronicRefunds", request.electronicRefundsPaise()).addValue("cashRefunds", request.cashRefundsPaise())
                .addValue("reference", request.reference()).addValue("actor", actor));
    }

    Report report(UUID tenant, UUID branch, Instant from, Instant to, int paymentPage, int refundPage) {
        var payments = payments(tenant, branch, from, to, paymentPage);
        var refunds = refunds(tenant, branch, from, to, refundPage);
        var unconfirmed = unconfirmedCheckouts(tenant, branch, from, to);
        return new Report(totals(tenant, branch, from, to), observation(tenant, branch, from, to),
                payments.stream().limit(PAGE_SIZE).toList(), refunds.stream().limit(PAGE_SIZE).toList(),
                payments.size()>PAGE_SIZE, refunds.size()>PAGE_SIZE,
                unconfirmed.stream().limit(PAGE_SIZE).toList(), unconfirmed.size()>PAGE_SIZE,
                unmatchedCaptures(tenant, branch, from, to));
    }

    private List<UnconfirmedCheckout> unconfirmedCheckouts(UUID tenant, UUID branch, Instant from, Instant to) {
        return jdbc.query("""
                SELECT p.id,a.gateway_order_id,a.amount_paise,a.submitted_at
                FROM pickup_orders p JOIN pickup_payment_attempts a ON a.order_id=p.id
                WHERE p.tenant_id=:tenant AND p.branch_id=:branch AND p.paid_at IS NULL
                    AND a.submitted_at>=:from AND a.submitted_at<:to
                ORDER BY a.submitted_at DESC,p.id LIMIT :limit
                """, page(shift(tenant, branch, from, to), 0), (r, row) -> new UnconfirmedCheckout(
                r.getObject("id",UUID.class),r.getString("gateway_order_id"),
                r.getLong("amount_paise"),time(r,"submitted_at")));
    }

    private List<UnmatchedCapture> unmatchedCaptures(UUID tenant, UUID branch, Instant from, Instant to) {
        return jdbc.query("""
                SELECT c.gateway_payment_id,c.gateway_order_id,c.amount_paise,c.currency,c.observed_at,
                    COALESCE(p.paid_at IS NOT NULL AND p.gateway_payment_id<>c.gateway_payment_id
                        AND p.amount_paise=c.amount_paise AND p.currency=c.currency,FALSE) AS possible_duplicate
                FROM pickup_capture_checks c JOIN branches b ON b.id=c.branch_id
                LEFT JOIN pickup_orders p ON p.gateway_order_id=c.gateway_order_id
                    AND p.branch_id=c.branch_id AND p.tenant_id=b.tenant_id
                WHERE b.tenant_id=:tenant AND c.branch_id=:branch AND NOT c.matched
                    AND c.observed_at>=:from AND c.observed_at<:to
                ORDER BY c.observed_at DESC,c.gateway_payment_id LIMIT :limit
                """, shift(tenant, branch, from, to).addValue("limit", PAGE_SIZE), (r, row) ->
                new UnmatchedCapture(r.getString("gateway_payment_id"),r.getString("gateway_order_id"),
                        r.getLong("amount_paise"),r.getString("currency"),time(r,"observed_at"),
                        r.getBoolean("possible_duplicate")));
    }

    private static final RowMapper<Refund> refundRow = (r, row) -> new Refund(r.getObject("id",UUID.class),
            Source.valueOf(r.getString("payment_source")),r.getObject("payment_id",UUID.class),r.getString("channel"),
            r.getLong("amount_paise"),Reason.valueOf(r.getString("reason")),Status.valueOf(r.getString("status")),
            r.getString("reference"),time(r,"requested_at"),time(r,"updated_at"),time(r,"completed_at"));

    private static Payment payment(ResultSet r) throws SQLException {
        return new Payment(Source.valueOf(r.getString("source")),r.getObject("id",UUID.class),
                r.getString("order_reference"),r.getString("payment_reference"),r.getString("channel"),
                r.getLong("amount"),time(r,"confirmed_at"));
    }

    private static Instant time(ResultSet r, String column) throws SQLException {
        OffsetDateTime date = r.getObject(column, OffsetDateTime.class);
        return date == null ? null : date.toInstant();
    }

    private static MapSqlParameterSource scope(UUID tenant, UUID branch) {
        return new MapSqlParameterSource("tenant",tenant).addValue("branch",branch);
    }

    private static MapSqlParameterSource shift(UUID tenant, UUID branch, Instant from, Instant to) {
        return scope(tenant, branch).addValue("from", from.atOffset(ZoneOffset.UTC))
                .addValue("to", to.atOffset(ZoneOffset.UTC));
    }

    private static MapSqlParameterSource page(MapSqlParameterSource params, int page) {
        return params.addValue("limit", PAGE_SIZE+1).addValue("offset", page*PAGE_SIZE);
    }
}
