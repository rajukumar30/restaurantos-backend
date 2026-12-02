package com.restaurantos.modules.service;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RestaurantServiceTypeDao {
    private final JdbcTemplate jdbc;

    public RestaurantServiceTypeDao(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    RestaurantServiceType current(UUID tenant, boolean lock) {
        return jdbc.query("SELECT service_type FROM tenants WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> RestaurantServiceType.valueOf(rs.getString(1)), tenant).stream().findFirst().orElse(null);
    }

    boolean hasActiveTables(UUID tenant) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM table_visits WHERE tenant_id=? AND status IN ('OPEN','PAYMENT_PENDING'))
                OR EXISTS(SELECT 1 FROM restaurant_orders WHERE tenant_id=? AND status IN ('NEW','ACCEPTED','PREPARING','READY'))
                """, Boolean.class, tenant, tenant));
    }

    boolean hasUnfinishedSelfService(UUID tenant) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM pickup_orders o WHERE o.tenant_id=?
                    AND (o.paid_at IS NULL OR EXISTS (
                        SELECT 1 FROM pickup_items i WHERE i.order_id=o.id AND i.status<>'COLLECTED'
                    ))
                )
                """, Boolean.class, tenant));
    }

    void update(UUID tenant, RestaurantServiceType type) {
        jdbc.update("UPDATE tenants SET service_type=?,updated_at=now() WHERE id=?", type.name(), tenant);
    }
}
