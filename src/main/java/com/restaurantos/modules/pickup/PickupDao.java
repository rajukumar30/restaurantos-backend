package com.restaurantos.modules.pickup;

import com.restaurantos.modules.gst.GstDao;
import com.restaurantos.modules.gst.GstDto;
import com.restaurantos.modules.growth.repository.PromotionAvailability;
import com.restaurantos.modules.orders.dto.CheckoutDto.Coupon;
import com.restaurantos.modules.orders.dto.CheckoutDto.CustomerHistory;
import com.restaurantos.modules.pickup.PickupDto.Contact;
import com.restaurantos.modules.pickup.PickupDto.Item;
import com.restaurantos.modules.pickup.PickupDto.Order;
import com.restaurantos.modules.pickup.PickupDto.PaymentReview;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class PickupDao {
    record Branch(UUID tenantId, String slug, boolean enabled, boolean selfService) {}
    record CheckoutRow(UUID id, UUID branchId, String gatewayOrder, String merchantKey, long amount,
                       boolean paid, String cartHash, String currency) {}
    private record Paid(UUID tenant, UUID order, long gst) {}
    private record LegacyContact(UUID id, UUID tenant, UUID branch, Contact contact) {}
    private record EncryptedContact(UUID id, UUID tenant, UUID branch, String ciphertext) {}
    private final JdbcTemplate jdbc;
    private final PickupContactEncryption encryption;
    private final GstDao gst;

    PickupDao(JdbcTemplate jdbc, PickupContactEncryption encryption) {
        this.jdbc = jdbc;
        this.encryption = encryption;
        this.gst = new GstDao(jdbc);
    }

    Branch branch(UUID branch, boolean lock) {
        return jdbc.query("""
                SELECT b.tenant_id, t.slug, b.pickup_enabled, t.service_type FROM branches b JOIN tenants t ON t.id=b.tenant_id
                WHERE b.id=? AND b.status='ACTIVE' AND t.status='ACTIVE'
                """ + (lock ? " FOR SHARE OF t" : ""), (rs, n) -> new Branch(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3), "SELF_SERVICE_DINE_IN".equals(rs.getString(4))), branch)
                .stream().findFirst().orElse(null);
    }

    void enable(UUID tenant, UUID branch, boolean enabled) {
        jdbc.update("UPDATE branches SET pickup_enabled=? WHERE tenant_id=? AND id=?", enabled, tenant, branch);
    }

    Coupon coupon(UUID tenant, UUID branch, String code, boolean lock) {
        return jdbc.query("""
                SELECT p.id,p.code,p.discount_type,p.discount_value,p.minimum_order_amount,p.customer_eligibility,
                       p.per_customer_limit,p.max_discount,p.minimum_prior_visits
                """ + PromotionAvailability.FROM
                + " AND p.code=?" + (lock ? " FOR UPDATE OF p" : ""), (rs, row) ->
                new Coupon(rs.getObject(1, UUID.class),rs.getString(2),
                    rs.getString(3),rs.getBigDecimal(4),rs.getBigDecimal(5),rs.getString(6),rs.getObject(7,Integer.class),
                    rs.getBigDecimal(8),rs.getInt(9)), branch, tenant, code).stream().findFirst().orElse(null);
    }

    void lockCouponCustomer(UUID tenant, String phone) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", (rs,row) -> 0,tenant+":"+phone);
    }

    long couponCustomerUses(UUID tenant, UUID promotion, UUID account, String phone) {
        return jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM pickup_promotion_reservations r JOIN pickup_orders o ON o.id=r.order_id
                         WHERE o.tenant_id=? AND r.promotion_id=? AND o.history_account_id=?)
                     + (SELECT count(*) FROM checkout_promotion_redemptions
                         WHERE tenant_id=? AND promotion_id=? AND customer_phone=? AND status IN ('RESERVED','REDEEMED'))
                """, Long.class, tenant,promotion,account,tenant,promotion,phone);
    }

    CustomerHistory couponCustomerHistory(UUID tenant, UUID account, String phone) {
        return jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM pickup_orders WHERE tenant_id=? AND history_account_id=? AND paid_at IS NOT NULL)
                     + (SELECT count(DISTINCT v.id) FROM restaurant_orders o JOIN table_visits v ON v.id=o.table_visit_id
                         WHERE o.tenant_id=? AND o.customer_phone=? AND o.status='SERVED' AND v.floor_paid_at IS NOT NULL),
                   EXISTS (SELECT 1 FROM pickup_promotion_reservations r JOIN pickup_orders o ON o.id=r.order_id
                        JOIN restaurant_promotions p ON p.id=r.promotion_id
                        WHERE o.tenant_id=? AND o.history_account_id=? AND o.paid_at IS NULL AND p.customer_eligibility='NEW')
                   OR EXISTS (SELECT 1 FROM checkout_promotion_redemptions r JOIN restaurant_promotions p ON p.id=r.promotion_id
                        WHERE r.tenant_id=? AND r.customer_phone=? AND r.status='RESERVED' AND p.customer_eligibility='NEW')
                """, (rs,row) -> new CustomerHistory(rs.getLong(1),rs.getBoolean(2)),
                tenant,account,tenant,phone,tenant,account,tenant,phone);
    }

    boolean reserveCoupon(UUID tenant, UUID branch, UUID order, UUID promotion, String code, long discount) {
        int updated = jdbc.update("UPDATE restaurant_promotions SET usage_count=usage_count+1 WHERE tenant_id=? AND id=? AND EXISTS(SELECT 1 "
                + PromotionAvailability.FROM + " AND p.id=?)",tenant,promotion,branch,tenant,promotion);
        if (updated != 1) return false;
        jdbc.update("INSERT INTO pickup_promotion_reservations(order_id,promotion_id,code,discount_paise) VALUES(?,?,?,?)",
                order,promotion,code,discount);
        return true;
    }

    void lockCheckoutToken(String tokenHash) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", (rs,row) -> 0,"pickup:" + tokenHash);
    }

    CheckoutRow checkout(String tokenHash, boolean lock) {
        return jdbc.query("""
                SELECT id, branch_id, gateway_order_id, merchant_key_id, amount_paise,
                       paid_at IS NOT NULL, cart_hash, currency
                FROM pickup_orders WHERE guest_token_hash=?
                """ + (lock ? " FOR UPDATE" : ""), (rs, n) -> new CheckoutRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getLong(5), rs.getBoolean(6), rs.getString(7), rs.getString(8)), tokenHash)
                .stream().findFirst().orElse(null);
    }

    boolean insert(UUID id, UUID tenant, UUID branch, String tokenHash, String cartHash, String key, long amount, Contact contact, String notes) {
        return insert(id,tenant,branch,tokenHash,cartHash,key,amount,contact,notes,null);
    }

    boolean insert(UUID id, UUID tenant, UUID branch, String tokenHash, String cartHash, String key, long amount,
                   Contact contact, String notes, UUID historyAccount) {
        String stored = encryption.writesEncrypted() ? encryption.encrypt(tenant, branch, id, contact) : null;
        return jdbc.update("""
                INSERT INTO pickup_orders(id, tenant_id, branch_id, guest_token_hash, cart_hash, merchant_key_id,
                    amount_paise, guest_name, guest_phone, guest_contact_ciphertext, notes, history_account_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (guest_token_hash) DO NOTHING
                """, id, tenant, branch, tokenHash, cartHash, key, amount,
                stored == null ? contact.name() : null, stored == null ? contact.phone() : null, stored, notes, historyAccount) == 1;
    }

    void updateGuestDetails(UUID tenant, UUID branch, UUID order, Contact contact, String notes) {
        String stored = encryption.writesEncrypted() ? encryption.encrypt(tenant, branch, order, contact) : null;
        int updated = jdbc.update("""
                UPDATE pickup_orders SET guest_name=?, guest_phone=?, guest_contact_ciphertext=?, notes=?
                WHERE tenant_id=? AND branch_id=? AND id=? AND paid_at IS NULL
                AND (guest_contact_ciphertext IS NULL OR ?)
                """, stored == null ? contact.name() : null, stored == null ? contact.phone() : null,
                stored, notes, tenant, branch, order, stored != null);
        if (updated != 1) throw new IllegalStateException("Pickup contact update is unavailable");
    }

    int backfillContacts(int limit) {
        var rows = jdbc.query("""
                SELECT id, tenant_id, branch_id, guest_name, guest_phone
                FROM pickup_orders WHERE guest_contact_ciphertext IS NULL AND guest_name IS NOT NULL
                ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED
                """, (rs, n) -> new LegacyContact(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), new Contact(rs.getString(4), rs.getString(5))), limit);
        for (var row : rows) {
            String stored = encryption.encrypt(row.tenant(), row.branch(), row.id(), row.contact());
            jdbc.update("""
                    UPDATE pickup_orders SET guest_contact_ciphertext=?, guest_name=NULL, guest_phone=NULL
                    WHERE tenant_id=? AND branch_id=? AND id=? AND guest_contact_ciphertext IS NULL
                    """, stored, row.tenant(), row.branch(), row.id());
        }
        return rows.size();
    }

    int rotateContacts(String sourceKey, int limit) {
        encryption.requireRotationSource(sourceKey);
        var rows = jdbc.query("""
                SELECT id, tenant_id, branch_id, guest_contact_ciphertext
                FROM pickup_orders
                WHERE guest_contact_ciphertext IS NOT NULL AND split_part(guest_contact_ciphertext, ':', 2)=?
                ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED
                """, (rs, n) -> new EncryptedContact(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4)), sourceKey, limit);
        for (var row : rows) {
            var contact = encryption.decrypt(row.tenant(), row.branch(), row.id(), row.ciphertext());
            var replacement = encryption.encrypt(row.tenant(), row.branch(), row.id(), contact);
            jdbc.update("""
                    UPDATE pickup_orders SET guest_contact_ciphertext=?
                    WHERE tenant_id=? AND branch_id=? AND id=?
                    """, replacement, row.tenant(), row.branch(), row.id());
        }
        return rows.size();
    }

    void insertItem(UUID order, UUID itemId, String name, int quantity, long unitPrice, int prepMinutes) {
        jdbc.update("""
                INSERT INTO pickup_items(order_id, menu_item_id, name, quantity, unit_price_paise, prep_minutes)
                VALUES (?,?,?,?,?,?)
                """, order, itemId, name, quantity, unitPrice, prepMinutes);
    }

    Optional<GstDto.Profile> gst(UUID tenant, UUID branch) { return gst.active(tenant, branch); }

    void setGst(UUID order, UUID profile, long added) {
        jdbc.update("UPDATE pickup_orders SET gst_profile_id=?,gst_paise=? WHERE id=?", profile, added, order);
    }

    void ensurePaymentAttempt(UUID order) {
        jdbc.update("""
                INSERT INTO pickup_payment_attempts(order_id, amount_paise, currency, submitted_at, gateway_order_id)
                SELECT id, amount_paise, currency,
                    CASE WHEN gateway_order_id IS NOT NULL THEN created_at END, gateway_order_id
                FROM pickup_orders WHERE id=?
                ON CONFLICT (order_id) DO NOTHING
                """, order);
    }

    boolean claimPaymentSubmission(UUID order) {
        return jdbc.update("""
                UPDATE pickup_payment_attempts SET submitted_at=NOW()
                WHERE order_id=? AND submitted_at IS NULL
                """, order) == 1;
    }

    void attachGateway(UUID order, String gatewayOrder) {
        // Keep the existing order column in sync for deployed versions that read it.
        int orderBound = jdbc.update("""
                UPDATE pickup_orders SET gateway_order_id=? WHERE id=?
                    AND (gateway_order_id IS NULL OR gateway_order_id=?)
                """, gatewayOrder, order, gatewayOrder);
        int attemptBound = jdbc.update("""
                UPDATE pickup_payment_attempts SET gateway_order_id=? WHERE order_id=?
                    AND (gateway_order_id IS NULL OR gateway_order_id=?)
                """, gatewayOrder, order, gatewayOrder);
        if (orderBound != 1 || attemptBound != 1) {
            throw new IllegalStateException("Pickup payment attempt is already bound to a different order");
        }
    }

    boolean claimReconciliation(UUID order) {
        return jdbc.update("""
                UPDATE pickup_payment_attempts SET last_reconciled_at=NOW()
                WHERE order_id=? AND submitted_at IS NOT NULL
                    AND (last_reconciled_at IS NULL OR last_reconciled_at <= NOW() - INTERVAL '30 seconds')
                """, order) == 1;
    }

    void capture(UUID branch, String key, String order, String payment, long amount, String currency) {
        jdbc.query("""
                UPDATE pickup_orders SET gateway_payment_id=?, paid_at=now(), pickup_number=nextval('pickup_number_seq')
                WHERE branch_id=? AND merchant_key_id=? AND gateway_order_id=? AND amount_paise=?
                    AND currency=? AND paid_at IS NULL
                    AND NOT EXISTS (SELECT 1 FROM pickup_orders used WHERE used.gateway_payment_id=?)
                RETURNING tenant_id,id,gst_paise
                """, (rs, n) -> new Paid(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3)),
                payment, branch, key, order, amount, currency, payment)
                .forEach(paid -> gst.issueForPickup(paid.tenant(), branch, paid.order(), amount, paid.gst()));
    }

    void recordCaptureCheck(UUID branch, String key, String order, String payment, long amount, String currency) {
        jdbc.update("""
                INSERT INTO pickup_capture_checks(branch_id,gateway_payment_id,gateway_order_id,amount_paise,currency,matched)
                SELECT ?,?,?,?,?,
                    EXISTS (SELECT 1 FROM pickup_orders WHERE branch_id=? AND merchant_key_id=?
                        AND gateway_order_id=? AND gateway_payment_id=? AND amount_paise=? AND currency=?)
                ON CONFLICT (branch_id,gateway_payment_id) DO UPDATE
                    SET matched=EXCLUDED.matched, gateway_order_id=EXCLUDED.gateway_order_id,
                        amount_paise=EXCLUDED.amount_paise, currency=EXCLUDED.currency
                    WHERE NOT pickup_capture_checks.matched AND EXCLUDED.matched
                """, branch, payment, order, amount, currency, branch, key, order, payment, amount, currency);
    }

    List<PaymentReview> paymentReview(UUID tenant, UUID branch) {
        return jdbc.query("""
                SELECT c.gateway_payment_id,c.gateway_order_id,c.amount_paise,c.currency,c.observed_at
                FROM pickup_capture_checks c JOIN branches b ON b.id=c.branch_id
                WHERE b.tenant_id=? AND c.branch_id=? AND NOT c.matched
                ORDER BY c.observed_at DESC, c.gateway_payment_id LIMIT 50
                """, (rs, row) -> new PaymentReview(rs.getString(1),rs.getString(2),rs.getLong(3),
                        rs.getString(4), rs.getTimestamp(5).toInstant()), tenant, branch);
    }

    Order tracking(UUID branch, String tokenHash) {
        return jdbc.query("""
                SELECT o.id,o.pickup_number,o.amount_paise,o.paid_at,o.notes,r.code AS coupon_code,r.discount_paise,o.gst_paise
                FROM pickup_orders o LEFT JOIN pickup_promotion_reservations r ON r.order_id=o.id
                WHERE o.branch_id=? AND o.guest_token_hash=?
                """, (rs, n) -> header(rs, null), branch, tokenHash).stream().findFirst().map(this::withItems).orElse(null);
    }

    List<Order> orders(UUID tenant, UUID branch, boolean collected, boolean includeContact) {
        String fields = includeContact ? ", o.guest_name, o.guest_phone, o.guest_contact_ciphertext" : "";
        String sort = collected ? "o.paid_at DESC, o.id DESC" : "o.paid_at";
        List<Order> headers = jdbc.query("""
                SELECT o.id, o.pickup_number, o.amount_paise, o.paid_at, o.notes,r.code AS coupon_code,r.discount_paise,o.gst_paise%s
                FROM pickup_orders o LEFT JOIN pickup_promotion_reservations r ON r.order_id=o.id
                WHERE o.tenant_id=? AND o.branch_id=? AND o.paid_at IS NOT NULL
                AND EXISTS (SELECT 1 FROM pickup_items i WHERE i.order_id=o.id AND i.status <> 'COLLECTED') <> ?
                ORDER BY %s LIMIT 150
                """.formatted(fields, sort), (rs, n) -> header(rs,
                includeContact ? readContact(rs, tenant, branch) : null), tenant, branch, collected);
        return withItems(headers);
    }

    List<Order> findPaidOrder(UUID tenant, UUID branch, long pickupNumber) {
        return withItems(jdbc.query("""
                SELECT o.id,o.pickup_number,o.amount_paise,o.paid_at,o.notes,r.code AS coupon_code,r.discount_paise,o.gst_paise
                FROM pickup_orders o LEFT JOIN pickup_promotion_reservations r ON r.order_id=o.id
                WHERE o.tenant_id=? AND o.branch_id=? AND o.pickup_number=? AND o.paid_at IS NOT NULL
                """, (rs, n) -> header(rs, null), tenant, branch, pickupNumber));
    }

    void auditContacts(UUID actor, UUID tenant, UUID branch, List<Order> orders) {
        var disclosed = orders.stream().filter(order -> order.contact() != null)
                .map(order -> new Object[]{actor, tenant, branch, order.id()}).toList();
        if (!disclosed.isEmpty()) {
            jdbc.batchUpdate("""
                    INSERT INTO pickup_contact_access_audit(actor_user_id,tenant_id,branch_id,order_id)
                    VALUES (?,?,?,?)
                    """, disclosed);
        }
    }

    private List<Order> withItems(List<Order> headers) {
        if (headers.isEmpty()) return List.of();
        var parameters = new org.springframework.jdbc.core.namedparam.MapSqlParameterSource(
                "orders", headers.stream().map(Order::id).toList());
        var items = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc).query("""
                SELECT order_id, id, name, quantity, unit_price_paise, prep_minutes, status
                FROM pickup_items WHERE order_id IN (:orders) ORDER BY prep_minutes, id
                """, parameters, rs -> {
            var result = new java.util.HashMap<UUID, List<Item>>();
            while (rs.next()) result.computeIfAbsent(rs.getObject("order_id", UUID.class), ignored -> new java.util.ArrayList<>())
                    .add(item(rs, 0));
            return result;
        });
        return headers.stream().map(h -> new Order(h.id(), h.pickupNumber(), h.amountPaise(), h.paidAt(),
                items.getOrDefault(h.id(), List.of()), h.notes(), h.contact(), h.couponCode(), h.discountPaise(), h.gstPaise())).toList();
    }

    List<String> readyNumbers(UUID branch) {
        return jdbc.query("""
                SELECT o.pickup_number FROM pickup_orders o
                WHERE o.branch_id=? AND o.paid_at IS NOT NULL
                AND EXISTS (SELECT 1 FROM pickup_items i WHERE i.order_id=o.id AND i.status='READY')
                ORDER BY o.paid_at LIMIT 30
                """, (rs, n) -> number(rs.getLong(1)), branch);
    }

    boolean advance(UUID tenant, UUID branch, UUID item, String expected, String next) {
        return jdbc.update("""
                UPDATE pickup_items i SET status=? FROM pickup_orders o
                WHERE i.order_id=o.id AND i.id=? AND o.tenant_id=? AND o.branch_id=?
                AND o.paid_at IS NOT NULL AND i.status=?
                """, next, item, tenant, branch, expected) == 1;
    }

    boolean itemHasStatus(UUID tenant, UUID branch, UUID item, String status) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM pickup_items i JOIN pickup_orders o ON o.id=i.order_id
                    WHERE o.tenant_id=? AND o.branch_id=? AND i.id=? AND i.status=? AND o.paid_at IS NOT NULL)
                """, Boolean.class, tenant, branch, item, status));
    }

    private Contact readContact(ResultSet rs, UUID tenant, UUID branch) throws SQLException {
        String stored = rs.getString("guest_contact_ciphertext");
        if (stored != null) return encryption.decrypt(tenant, branch, rs.getObject("id", UUID.class), stored);
        String name = rs.getString("guest_name");
        return name == null ? null : new Contact(name, rs.getString("guest_phone"));
    }

    private Order header(ResultSet rs, Contact contact) throws SQLException {
        var paid = rs.getTimestamp("paid_at");
        Instant paidAt = paid == null ? null : paid.toInstant();
        return new Order(rs.getObject("id", UUID.class), paid == null ? null : number(rs.getLong("pickup_number")),
                rs.getLong("amount_paise"), paidAt, List.of(), rs.getString("notes"), contact, rs.getString("coupon_code"), rs.getLong("discount_paise"), rs.getLong("gst_paise"));
    }

    private Order withItems(Order order) {
        List<Item> items = jdbc.query("""
                SELECT id, name, quantity, unit_price_paise, prep_minutes, status
                FROM pickup_items WHERE order_id=? ORDER BY prep_minutes, id
                """, this::item, order.id());
        return new Order(order.id(), order.pickupNumber(), order.amountPaise(), order.paidAt(), items, order.notes(), order.contact(), order.couponCode(), order.discountPaise(), order.gstPaise());
    }

    private Item item(ResultSet rs, int row) throws SQLException {
        return new Item(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("quantity"),
                rs.getLong("unit_price_paise"), rs.getInt("prep_minutes"), rs.getString("status"));
    }

    private static String number(long value) { return "P%03d".formatted(value); }
}
