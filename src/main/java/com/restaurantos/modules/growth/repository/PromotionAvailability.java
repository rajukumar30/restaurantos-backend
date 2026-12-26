package com.restaurantos.modules.growth.repository;

public final class PromotionAvailability {
 private PromotionAvailability() {}
 // Bind the serving branch first, then its tenant. Use the database statement clock.
 public static final String FROM = """
   FROM restaurant_promotions p JOIN branches b ON b.id=? AND b.tenant_id=p.tenant_id
   WHERE p.tenant_id=? AND b.status='ACTIVE' AND (p.branch_id IS NULL OR p.branch_id=b.id)
     AND p.active AND p.starts_at<=statement_timestamp() AND p.ends_at>statement_timestamp()
     AND (p.usage_limit IS NULL OR p.usage_count<p.usage_limit)
     AND promotion_window_open(p.weekday_mask,p.local_start,p.local_end,statement_timestamp() AT TIME ZONE b.timezone)
   """;
}
