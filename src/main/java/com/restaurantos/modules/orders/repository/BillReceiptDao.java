package com.restaurantos.modules.orders.repository;

import com.restaurantos.modules.gst.GstDao;
import com.restaurantos.modules.gst.GstDto;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public class BillReceiptDao {
    // Issue and download use the same eligibility check. A legacy inconsistency
    // such as an overpayment must be reconciled before rendering a paid receipt.
    public static final String FULLY_PAID = """
            v.status IN ('PAID','CLOSED')
            AND EXISTS (SELECT 1 FROM restaurant_orders o
                WHERE o.table_visit_id=v.id AND o.tenant_id=v.tenant_id AND o.branch_id=v.branch_id
                    AND o.status='SERVED' AND o.total_amount>0)
            AND NOT EXISTS (SELECT 1 FROM restaurant_orders o
                WHERE o.table_visit_id=v.id AND o.tenant_id=v.tenant_id AND o.branch_id=v.branch_id
                    AND o.status<>'CANCELLED' AND (o.status<>'SERVED' OR o.total_amount<>COALESCE(
                        (SELECT SUM(p.amount) FROM restaurant_order_payments p
                         WHERE p.tenant_id=o.tenant_id AND p.branch_id=o.branch_id AND p.order_id=o.id),0)))
            """;

    public static final String PICKUP_PAID = """
            o.paid_at IS NOT NULL
            AND EXISTS (SELECT 1 FROM pickup_items i WHERE i.order_id=o.id)
            """;
    public static final String VALID_LINK = "l.revoked_at IS NULL AND l.expires_at>statement_timestamp()";
    public static final String ACTIVE_SCOPE = """
            JOIN tenants t ON t.id=b.tenant_id AND t.status='ACTIVE'
            """;

    private final JdbcTemplate jdbc;
    private final GstDao gst;

    public BillReceiptDao(JdbcTemplate jdbc) { this.jdbc = jdbc; this.gst = new GstDao(jdbc); }

    /** The GST invoice for this bill, or null when it was settled without GST. */
    public GstDto.Invoice invoice(ReceiptData receipt) {
        return (receipt.pickupId() != null ? gst.pickupInvoice(receipt.tenantId(), receipt.pickupId())
                : gst.visitInvoice(receipt.tenantId(), receipt.visitId())).orElse(null);
    }

    public record ReceiptData(UUID visitId, String billNumber, String tableName, UUID tenantId, UUID branchId, UUID pickupId) {
        public ReceiptData(UUID visitId, String billNumber, String tableName, UUID tenantId, UUID branchId) {
            this(visitId,billNumber,tableName,tenantId,branchId,null);
        }
    }

    public record PickupReceiptScope(UUID tenant,UUID order) {}

    public PickupReceiptScope lockPaidPickup(UUID branch, String guestHash) {
        return jdbc.query("""
            SELECT o.tenant_id,o.id FROM pickup_orders o
            JOIN branches b ON b.id=o.branch_id AND b.tenant_id=o.tenant_id AND b.status='ACTIVE'
            """+ACTIVE_SCOPE+"""
            WHERE o.branch_id=? AND o.guest_token_hash=? AND
            """+PICKUP_PAID+" FOR UPDATE OF o", (rs,i)->new PickupReceiptScope(rs.getObject(1,UUID.class),
                rs.getObject(2,UUID.class)),branch,guestHash).stream().findFirst().orElse(null);
    }

    public int activeLinks(UUID visit, UUID pickup) {
        return jdbc.queryForObject("""
            SELECT count(*) FROM bill_receipt_links l WHERE (l.visit_id=? OR l.pickup_order_id=?) AND
            """+VALID_LINK,Integer.class,visit,pickup);
    }

    public String lockVisitStatus(UUID tenantId, UUID visitId, UUID branchId) {
        return jdbc.query("""
            SELECT v.status FROM table_visits v
            WHERE v.id=? AND v.tenant_id=? AND v.branch_id=? FOR UPDATE
            """, (rs,i) -> rs.getString(1), visitId, tenantId, branchId).stream().findFirst().orElse(null);
    }

    public boolean hasConfirmedPayment(UUID tenantId, UUID branchId, UUID visitId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM table_visits v
                WHERE v.id=? AND v.tenant_id=? AND v.branch_id=? AND
            """ + FULLY_PAID + ")", Boolean.class, visitId, tenantId, branchId));
    }

    public void deleteExistingLinks(UUID tenantId, UUID visitId) {
        jdbc.update("DELETE FROM bill_receipt_links WHERE visit_id=? AND tenant_id=?", visitId, tenantId);
    }

    public void insertLink(String tokenHash, UUID tenantId, UUID visitId, UUID pickupId, Instant expiry) {
        jdbc.update("""
            INSERT INTO bill_receipt_links(token_hash,tenant_id,visit_id,pickup_order_id,expires_at)
            VALUES(?,?,?,?,?)
            """, tokenHash, tenantId, visitId, pickupId, Timestamp.from(expiry));
    }

    public ReceiptData findValidReceipt(String tokenHash) {
        return jdbc.query("""
            SELECT v.id,v.bill_number,rt.display_name,v.tenant_id,v.branch_id,NULL::uuid
            FROM bill_receipt_links l
            JOIN table_visits v ON v.id=l.visit_id AND v.tenant_id=l.tenant_id
            JOIN restaurant_tables rt ON rt.id=v.table_id AND rt.tenant_id=v.tenant_id AND rt.branch_id=v.branch_id
            JOIN branches b ON b.id=v.branch_id AND b.tenant_id=v.tenant_id AND b.status='ACTIVE'
            """+ACTIVE_SCOPE+" WHERE l.token_hash=? AND "+VALID_LINK+" AND "+FULLY_PAID+"""
            UNION ALL
            SELECT NULL::uuid,'P'||lpad(o.pickup_number::text,greatest(3,length(o.pickup_number::text)),'0'),
                b.name,o.tenant_id,o.branch_id,o.id
            FROM bill_receipt_links l
            JOIN pickup_orders o ON o.id=l.pickup_order_id AND o.tenant_id=l.tenant_id
            JOIN branches b ON b.id=o.branch_id AND b.tenant_id=o.tenant_id AND b.status='ACTIVE'
            """+ACTIVE_SCOPE+" WHERE l.token_hash=? AND "+VALID_LINK+" AND "+PICKUP_PAID,
            (rs,i) -> new ReceiptData(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),
                rs.getObject(4,UUID.class),rs.getObject(5,UUID.class),rs.getObject(6,UUID.class)),tokenHash,tokenHash)
            .stream().findFirst().orElse(null);
    }

    public List<String> items(ReceiptData receipt) {
        if (receipt.pickupId()!=null) {
            return jdbc.query("""
                SELECT label FROM (
                  SELECT name || ' x' || quantity || '  INR ' || (quantity*unit_price_paise/100.0)::numeric(12,2) AS label,0 AS sort
                  FROM pickup_items WHERE order_id=?
                  UNION ALL
                  SELECT 'Coupon ' || code || ' - INR ' || (discount_paise/100.0)::numeric(12,2),1
                  FROM pickup_promotion_reservations WHERE order_id=?
                ) lines ORDER BY sort,label
                """,(rs,i)->rs.getString(1),receipt.pickupId(),receipt.pickupId());
        }
        return jdbc.query("""
            SELECT label FROM (
              SELECT oi.item_name || ' x' || oi.quantity || '  INR ' || oi.line_total AS label,0 AS sort,o.created_at AS order_at,oi.created_at AS item_at
              FROM restaurant_orders o JOIN restaurant_order_items oi ON oi.order_id=o.id AND oi.tenant_id=o.tenant_id
              WHERE o.tenant_id=? AND o.branch_id=? AND o.table_visit_id=? AND o.status <> 'CANCELLED'
              UNION ALL
              SELECT 'Coupon ' || code || ' - INR ' || discount,1,created_at,created_at
              FROM checkout_promotion_redemptions WHERE tenant_id=? AND branch_id=? AND visit_id=? AND status='REDEEMED'
            ) lines ORDER BY sort,order_at,item_at
            """, (rs,i) -> rs.getString(1), receipt.tenantId(),receipt.branchId(),receipt.visitId(),
            receipt.tenantId(),receipt.branchId(),receipt.visitId());
    }

    public BigDecimal total(ReceiptData receipt) {
        if (receipt.pickupId()!=null) return jdbc.queryForObject("""
            SELECT (amount_paise/100.0)::numeric(12,2) FROM pickup_orders WHERE id=? AND tenant_id=? AND branch_id=?
            """,BigDecimal.class,receipt.pickupId(),receipt.tenantId(),receipt.branchId());
        return jdbc.queryForObject("""
            SELECT COALESCE(SUM(total_amount),0) FROM restaurant_orders
            WHERE tenant_id=? AND branch_id=? AND table_visit_id=? AND status <> 'CANCELLED'
            """, BigDecimal.class, receipt.tenantId(),receipt.branchId(),receipt.visitId());
    }
}
