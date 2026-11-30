package com.restaurantos.modules.growth.repository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
@Repository
public class GuestFeedbackDao{
 private final JdbcTemplate jdbc;
 public GuestFeedbackDao(JdbcTemplate jdbc){this.jdbc=jdbc;}
 /** A receipt capability is scoped to a fully paid visit; duplicate feedback is harmless. */
 public boolean submit(String hash,int rating,String comment){
  return Boolean.TRUE.equals(jdbc.queryForObject("""
   WITH valid AS (
    SELECT v.id,v.tenant_id FROM bill_receipt_links l
    JOIN table_visits v ON v.id=l.visit_id AND v.tenant_id=l.tenant_id
    JOIN tenants t ON t.id=v.tenant_id AND t.status='ACTIVE'
    WHERE l.token_hash=? AND l.revoked_at IS NULL AND l.expires_at>now()
      AND v.status IN ('PAID','CLOSED')
      AND EXISTS(SELECT 1 FROM restaurant_orders o WHERE o.table_visit_id=v.id AND o.tenant_id=v.tenant_id AND o.branch_id=v.branch_id AND o.status='SERVED' AND o.total_amount>0)
      AND NOT EXISTS(SELECT 1 FROM restaurant_orders o WHERE o.table_visit_id=v.id AND o.tenant_id=v.tenant_id AND o.branch_id=v.branch_id AND o.status<>'CANCELLED'
        AND (o.status<>'SERVED' OR o.total_amount>coalesce((SELECT sum(p.amount) FROM restaurant_order_payments p WHERE p.tenant_id=o.tenant_id AND p.branch_id=o.branch_id AND p.order_id=o.id),0)))
   ), inserted AS (
    INSERT INTO customer_feedback(id,tenant_id,visit_id,rating,comment)
    SELECT gen_random_uuid(),tenant_id,id,?,? FROM valid
    ON CONFLICT (tenant_id,visit_id) DO NOTHING RETURNING id
   )
   SELECT EXISTS(SELECT 1 FROM valid)
   """,Boolean.class,hash,rating,comment));
 }
}
