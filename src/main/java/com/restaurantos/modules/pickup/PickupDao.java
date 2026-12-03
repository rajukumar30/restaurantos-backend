package com.restaurantos.modules.pickup;

import com.restaurantos.modules.pickup.PickupDto.Contact;
import com.restaurantos.modules.pickup.PickupDto.Item;
import com.restaurantos.modules.pickup.PickupDto.Order;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class PickupDao {
    record Branch(UUID tenantId, String slug, boolean enabled, boolean selfService) {}
    record CheckoutRow(UUID id, UUID branchId, String gatewayOrder, String merchantKey, long amount,
                       boolean paid, String cartHash) {}
    private final JdbcTemplate jdbc;

    PickupDao(JdbcTemplate jdbc) { this.jdbc = jdbc; }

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

    CheckoutRow checkout(String tokenHash, boolean lock) {
        return jdbc.query("""
                SELECT id, branch_id, gateway_order_id, merchant_key_id, amount_paise,
                       paid_at IS NOT NULL, cart_hash
                FROM pickup_orders WHERE guest_token_hash=?
                """ + (lock ? " FOR UPDATE" : ""), (rs, n) -> new CheckoutRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getLong(5), rs.getBoolean(6), rs.getString(7)), tokenHash)
                .stream().findFirst().orElse(null);
    }

    boolean insert(UUID id, UUID tenant, UUID branch, String tokenHash, String cartHash, String key, long amount, Contact contact, String notes) {
        return jdbc.update("""
                INSERT INTO pickup_orders(id, tenant_id, branch_id, guest_token_hash, cart_hash, merchant_key_id, amount_paise, guest_name, guest_phone, notes)
                VALUES (?,?,?,?,?,?,?,?,?,?) ON CONFLICT (guest_token_hash) DO NOTHING
                """, id, tenant, branch, tokenHash, cartHash, key, amount, contact.name(), contact.phone(), notes) == 1;
    }

    void updateGuestDetails(UUID order, Contact contact, String notes) {
        jdbc.update("UPDATE pickup_orders SET guest_name=?, guest_phone=?, notes=? WHERE id=? AND paid_at IS NULL",
                contact.name(), contact.phone(), notes, order);
    }

    void insertItem(UUID order, UUID itemId, String name, int quantity, long unitPrice, int prepMinutes) {
        jdbc.update("""
                INSERT INTO pickup_items(order_id, menu_item_id, name, quantity, unit_price_paise, prep_minutes)
                VALUES (?,?,?,?,?,?)
                """, order, itemId, name, quantity, unitPrice, prepMinutes);
    }

    void attachGateway(UUID order, String gatewayOrder) {
        jdbc.update("UPDATE pickup_orders SET gateway_order_id=? WHERE id=?", gatewayOrder, order);
    }

    void capture(UUID branch, String key, String order, String payment, long amount) {
        jdbc.update("""
                UPDATE pickup_orders SET gateway_payment_id=?, paid_at=now(), pickup_number=nextval('pickup_number_seq')
                WHERE branch_id=? AND merchant_key_id=? AND gateway_order_id=? AND amount_paise=? AND paid_at IS NULL
                """, payment, branch, key, order, amount);
    }

    Order tracking(UUID branch, String tokenHash) {
        return jdbc.query("""
                SELECT id, pickup_number, amount_paise, paid_at, notes, NULL AS guest_name, NULL AS guest_phone FROM pickup_orders
                WHERE branch_id=? AND guest_token_hash=?
                """, this::header, branch, tokenHash).stream().findFirst().map(this::withItems).orElse(null);
    }

    List<Order> queue(UUID tenant, UUID branch, boolean includeContact) {
        List<Order> headers = jdbc.query("""
                SELECT o.id, o.pickup_number, o.amount_paise, o.paid_at, o.notes,
                       CASE WHEN ? THEN o.guest_name END AS guest_name,
                       CASE WHEN ? THEN o.guest_phone END AS guest_phone
                FROM pickup_orders o
                WHERE o.tenant_id=? AND o.branch_id=? AND o.paid_at IS NOT NULL
                AND EXISTS (SELECT 1 FROM pickup_items i WHERE i.order_id=o.id AND i.status <> 'COLLECTED')
                ORDER BY o.paid_at LIMIT 150
                """, this::header, includeContact, includeContact, tenant, branch);
        return withItems(headers);
    }

    List<Order> collectedOrders(UUID tenant, UUID branch) {
        List<Order> headers = jdbc.query("""
                SELECT o.id, o.pickup_number, o.amount_paise, o.paid_at, o.notes, o.guest_name, o.guest_phone FROM pickup_orders o
                WHERE o.tenant_id=? AND o.branch_id=? AND o.paid_at IS NOT NULL
                AND NOT EXISTS (SELECT 1 FROM pickup_items i WHERE i.order_id=o.id AND i.status <> 'COLLECTED')
                ORDER BY o.paid_at DESC, o.id DESC LIMIT 150
                """, this::header, tenant, branch);
        return withItems(headers);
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
                items.getOrDefault(h.id(), List.of()), h.notes(), h.contact())).toList();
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

    private Order header(ResultSet rs, int row) throws SQLException {
        var paid = rs.getTimestamp("paid_at");
        Instant paidAt = paid == null ? null : paid.toInstant();
        String name = rs.getString("guest_name");
        Contact contact = name == null ? null : new Contact(name, rs.getString("guest_phone"));
        return new Order(rs.getObject("id", UUID.class), paid == null ? null : number(rs.getLong("pickup_number")),
                rs.getLong("amount_paise"), paidAt, List.of(), rs.getString("notes"), contact);
    }

    private Order withItems(Order order) {
        List<Item> items = jdbc.query("""
                SELECT id, name, quantity, unit_price_paise, prep_minutes, status
                FROM pickup_items WHERE order_id=? ORDER BY prep_minutes, id
                """, this::item, order.id());
        return new Order(order.id(), order.pickupNumber(), order.amountPaise(), order.paidAt(), items, order.notes(), order.contact());
    }

    private Item item(ResultSet rs, int row) throws SQLException {
        return new Item(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("quantity"),
                rs.getLong("unit_price_paise"), rs.getInt("prep_minutes"), rs.getString("status"));
    }

    private static String number(long value) { return "P%03d".formatted(value); }
}
