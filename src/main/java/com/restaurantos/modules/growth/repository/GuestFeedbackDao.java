package com.restaurantos.modules.growth.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import static com.restaurantos.modules.orders.repository.BillReceiptDao.*;

@Repository
public class GuestFeedbackDao {
    private final JdbcTemplate jdbc;

    public GuestFeedbackDao(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** The first review wins even when two guests sharing the same capability submit together. */
    public boolean submit(String hash,int rating,String comment) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            WITH valid_visit AS (
                SELECT v.id,v.tenant_id FROM bill_receipt_links l
                JOIN table_visits v ON v.id=l.visit_id AND v.tenant_id=l.tenant_id
                JOIN branches b ON b.id=v.branch_id AND b.tenant_id=v.tenant_id AND b.status='ACTIVE'
                """+ACTIVE_SCOPE+" WHERE l.token_hash=? AND "+VALID_LINK+" AND "+FULLY_PAID+"""
            ), valid_pickup AS (
                SELECT o.id,o.tenant_id FROM bill_receipt_links l
                JOIN pickup_orders o ON o.id=l.pickup_order_id AND o.tenant_id=l.tenant_id
                JOIN branches b ON b.id=o.branch_id AND b.tenant_id=o.tenant_id AND b.status='ACTIVE'
                """+ACTIVE_SCOPE+" WHERE l.token_hash=? AND "+VALID_LINK+" AND "+PICKUP_PAID+"""
                AND NOT EXISTS (SELECT 1 FROM pickup_items i WHERE i.order_id=o.id AND i.status<>'COLLECTED')
            ), visits AS (
                INSERT INTO customer_feedback(id,tenant_id,visit_id,rating,comment)
                SELECT gen_random_uuid(),tenant_id,id,?,? FROM valid_visit
                ON CONFLICT (tenant_id,visit_id) DO NOTHING
            ), pickups AS (
                INSERT INTO customer_feedback(id,tenant_id,pickup_order_id,rating,comment)
                SELECT gen_random_uuid(),tenant_id,id,?,? FROM valid_pickup
                ON CONFLICT (tenant_id,pickup_order_id) DO NOTHING
            )
            SELECT EXISTS(SELECT 1 FROM valid_visit) OR EXISTS(SELECT 1 FROM valid_pickup)
            """,Boolean.class,hash,hash,rating,comment,rating,comment));
    }
}
