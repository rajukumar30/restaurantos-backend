package com.restaurantos.modules.analytics.repository;
import com.restaurantos.modules.analytics.dto.OwnerAnalyticsDto.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.time.*;
import java.math.BigDecimal;
import java.util.*;
@Repository
public class OwnerAnalyticsDao {
 private final JdbcTemplate jdbc;
 public OwnerAnalyticsDao(JdbcTemplate jdbc){this.jdbc=jdbc;}
 public String timezone(UUID tenant,UUID branch){return jdbc.queryForObject("SELECT timezone FROM branches WHERE tenant_id=? AND id=?",String.class,tenant,branch);}
 public Report report(UUID tenant,UUID branch,LocalDate from,LocalDate to,ZoneId zone){
  var start=Timestamp.from(from.atStartOfDay(zone).toInstant());
  var end=Timestamp.from(to.plusDays(1).atStartOfDay(zone).toInstant());
  String tz=zone.getId();
  // One row per day, independently grouped orders and payment ledger; no join fan-out.
  List<Daily> daily=jdbc.query("""
   WITH o AS (
    SELECT (created_at AT TIME ZONE ?)::date AS day,
     count(*) FILTER(WHERE status<>'CANCELLED') AS orders,count(*) FILTER(WHERE status='CANCELLED') AS cancelled,
     coalesce(sum(total_amount-COALESCE(gst_tax,0)) FILTER(WHERE status<>'CANCELLED'),0) AS value
    FROM restaurant_orders WHERE tenant_id=? AND branch_id=? AND created_at>=? AND created_at<? GROUP BY 1
   ), p AS (
    SELECT (created_at AT TIME ZONE ?)::date AS day,sum(amount) AS collected
    FROM restaurant_order_payments WHERE tenant_id=? AND branch_id=? AND created_at>=? AND created_at<? GROUP BY 1
   )
   SELECT coalesce(o.day,p.day) AS day,coalesce(o.orders,0) AS orders,coalesce(o.cancelled,0) AS cancelled,
    coalesce(o.value,0) AS value,coalesce(p.collected,0) AS collected
   FROM o FULL JOIN p ON o.day=p.day ORDER BY 1
   """,(r,i)->new Daily(r.getObject("day",LocalDate.class),r.getLong("orders"),r.getLong("cancelled"),r.getBigDecimal("value"),r.getBigDecimal("collected")),tz,tenant,branch,start,end,tz,tenant,branch,start,end);
  List<Hour> hours=jdbc.query("""
   SELECT extract(hour FROM created_at AT TIME ZONE ?)::int AS hour,count(*) AS orders
   FROM restaurant_orders WHERE tenant_id=? AND branch_id=? AND created_at>=? AND created_at<? AND status<>'CANCELLED'
   GROUP BY 1 ORDER BY 1
   """,(r,i)->new Hour(r.getInt("hour"),r.getLong("orders")),tz,tenant,branch,start,end);
  List<Dish> dishes=jdbc.query("""
   SELECT i.item_name,sum(i.quantity) AS quantity,sum(i.line_total) AS value
   FROM restaurant_orders o JOIN restaurant_order_items i ON i.tenant_id=o.tenant_id AND i.order_id=o.id
   WHERE o.tenant_id=? AND o.branch_id=? AND o.created_at>=? AND o.created_at<? AND o.status<>'CANCELLED'
   GROUP BY i.item_name ORDER BY quantity DESC,i.item_name LIMIT 20
   """,(r,i)->new Dish(r.getString("item_name"),r.getLong("quantity"),r.getBigDecimal("value")),tenant,branch,start,end);
  List<Method> methods=jdbc.query("""
   SELECT method,sum(amount) AS collected FROM restaurant_order_payments
   WHERE tenant_id=? AND branch_id=? AND created_at>=? AND created_at<? GROUP BY method ORDER BY method
   """,(r,i)->new Method(r.getString("method"),r.getBigDecimal("collected")),tenant,branch,start,end);
  return new Report(from,to,tz,daily.stream().mapToLong(Daily::orders).sum(),daily.stream().mapToLong(Daily::cancelled).sum(),
   daily.stream().map(Daily::orderValue).reduce(BigDecimal.ZERO,BigDecimal::add),daily.stream().map(Daily::collected).reduce(BigDecimal.ZERO,BigDecimal::add),daily,hours,dishes,methods);
 }
}
