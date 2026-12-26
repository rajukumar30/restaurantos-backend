package com.restaurantos.modules.orders.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.UUID;

public final class OrderStatusGuard {
 private OrderStatusGuard(){}
 public static void lockTable(JdbcTemplate jdbc,UUID tenant,UUID branch,UUID order){
  jdbc.query("""
   SELECT t.id FROM restaurant_tables t JOIN restaurant_orders o ON o.table_id=t.id
    AND o.tenant_id=t.tenant_id AND o.branch_id=t.branch_id
   WHERE o.tenant_id=? AND o.branch_id=? AND o.id=? FOR UPDATE OF t
   """,(row,index)->row.getObject(1,UUID.class),tenant,branch,order);
 }
 public static final String MUTABLE="""
   AND status <> 'AWAITING_PAYMENT'
   AND NOT EXISTS(SELECT 1 FROM order_disputes d WHERE d.order_id=restaurant_orders.id AND d.status='OPEN')
   AND (table_visit_id IS NULL OR EXISTS(SELECT 1 FROM table_visits v WHERE v.id=restaurant_orders.table_visit_id
    AND v.tenant_id=restaurant_orders.tenant_id AND v.branch_id=restaurant_orders.branch_id AND v.status='OPEN'))
   """;
}
