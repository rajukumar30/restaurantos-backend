package com.restaurantos.modules.growth.repository;
import com.restaurantos.modules.growth.dto.GrowthDto.*;
import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.util.*;
@Repository
public class GrowthDao {
 private final JdbcTemplate jdbc;
 public GrowthDao(JdbcTemplate jdbc){this.jdbc=jdbc;}
 public boolean owner(UUID tenantId,UUID userId){
  Integer count=jdbc.queryForObject("""
   SELECT COUNT(*) FROM tenant_users tu
   JOIN tenants t ON t.id=tu.tenant_id AND t.status='ACTIVE'
   JOIN user_roles ur ON ur.tenant_id=tu.tenant_id AND ur.tenant_user_id=tu.id
   JOIN roles r ON r.id=ur.role_id
   WHERE tu.tenant_id=? AND tu.user_id=? AND tu.status='ACTIVE'
    AND ur.branch_id IS NULL AND r.role_key IN ('OWNER','RESTAURANT_OWNER')
   """,Integer.class,tenantId,userId);
  return count!=null&&count>0;
 }
 public List<Map<String,Object>> feedback(UUID tenantId){
  return jdbc.queryForList("""
   SELECT f.id,f.rating,f.comment,f.customer_name AS "customerName",
    f.created_at AS "createdAt",f.owner_reply AS "ownerReply",COALESCE(v.bill_number,'P'||lpad(o.pickup_number::text,greatest(3,length(o.pickup_number::text)),'0')) AS "orderNumber"
   FROM customer_feedback f LEFT JOIN table_visits v ON v.id=f.visit_id AND v.tenant_id=f.tenant_id
   LEFT JOIN pickup_orders o ON o.id=f.pickup_order_id AND o.tenant_id=f.tenant_id
   WHERE f.tenant_id=? ORDER BY f.created_at DESC LIMIT 500
   """,tenantId);
 }
 public int reply(UUID tenantId,UUID id,String message){
  return jdbc.update("UPDATE customer_feedback SET owner_reply=? WHERE tenant_id=? AND id=?",message,tenantId,id);
 }
 public List<Map<String,Object>> promotions(UUID tenantId){
  return jdbc.queryForList("""
   SELECT p.id,p.title,code,description,discount_type AS "discountType",
    discount_value AS "discountValue",minimum_order_amount AS "minimumOrderAmount",
    starts_at AS "startsAt",ends_at AS "endsAt",usage_limit AS "usageLimit",
    usage_count AS "usageCount",active,customer_eligibility AS "customerEligibility",per_customer_limit AS "perCustomerLimit",max_discount AS "maxDiscount",public_offer AS "publicOffer",minimum_prior_visits AS "minimumPriorVisits"
   ,p.branch_id AS "branchId",b.name AS "branchName",p.weekday_mask AS "weekdayMask",
    p.local_start::text AS "localStart",p.local_end::text AS "localEnd",
    stats.reserved,stats.redeemed,stats.released,stats.spend,stats.oldest AS "oldestReservation",
    (SELECT a.created_at FROM promotion_audit a WHERE a.tenant_id=p.tenant_id AND a.promotion_id=p.id ORDER BY a.id DESC LIMIT 1) AS "lastChange"
   FROM (SELECT * FROM restaurant_promotions WHERE tenant_id=? ORDER BY created_at DESC,id LIMIT 500) p
   LEFT JOIN branches b ON b.id=p.branch_id AND b.tenant_id=p.tenant_id
   CROSS JOIN LATERAL (SELECT min(created_at) FILTER(WHERE status='RESERVED') AS oldest,count(*) FILTER(WHERE status='RESERVED') AS reserved,
    count(*) FILTER(WHERE status='REDEEMED') AS redeemed,count(*) FILTER(WHERE status='RELEASED') AS released,
    coalesce(sum(discount) FILTER(WHERE status='REDEEMED'),0) AS spend
    FROM (
      SELECT created_at,status,discount FROM checkout_promotion_redemptions WHERE tenant_id=p.tenant_id AND promotion_id=p.id
      UNION ALL
      SELECT r.created_at,CASE WHEN o.paid_at IS NULL THEN 'RESERVED' ELSE 'REDEEMED' END,r.discount_paise / 100.0
      FROM pickup_promotion_reservations r JOIN pickup_orders o ON o.id=r.order_id
      WHERE o.tenant_id=p.tenant_id AND r.promotion_id=p.id
    ) ledger) stats
   ORDER BY p.created_at DESC,p.id
   """,tenantId);
 }
 public boolean activeBranch(UUID tenant,UUID branch){
  return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM branches WHERE tenant_id=? AND id=? AND status='ACTIVE')",Boolean.class,tenant,branch));
 }
 public void create(UUID id,UUID tenantId,PromotionRequest req){
  jdbc.update("""
   INSERT INTO restaurant_promotions
    (id,tenant_id,code,description,discount_type,discount_value,minimum_order_amount,starts_at,ends_at,usage_limit,customer_eligibility,per_customer_limit,max_discount,public_offer,minimum_prior_visits,branch_id,weekday_mask,local_start,local_end,title)
   VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
   """,id,tenantId,req.code().toUpperCase(Locale.ROOT),req.description(),
   req.discountType(),req.discountValue(),req.minimumOrderAmount(),
   Timestamp.from(req.startsAt().toInstant()),Timestamp.from(req.endsAt().toInstant()),req.usageLimit(),Objects.requireNonNullElse(req.customerEligibility(),"ALL"),req.perCustomerLimit(),req.maxDiscount(),Boolean.TRUE.equals(req.publicOffer()),Objects.requireNonNullElse(req.minimumPriorVisits(),1),req.branchId(),Objects.requireNonNullElse(req.weekdayMask(),127),req.localStart(),req.localEnd(),req.title());
 }
 public CustomerDirectory customers(UUID tenant,int page,String search){
  // Phone numbers were supplied by guests, not verified identity. Never expose full phone numbers here.
  var rows=jdbc.query("""
   WITH grouped AS (
    SELECT customer_phone,count(*) AS orders,count(DISTINCT coalesce(o.table_visit_id,o.id)) AS visits,
     count(DISTINCT v.id) FILTER(WHERE v.floor_paid_at IS NOT NULL AND v.status IN ('PAID','CLOSED') AND o.status='SERVED') AS paid_visits,
     sum(o.total_amount-COALESCE(o.gst_tax,0)) AS value,max(o.created_at) AS last_at,
     (array_agg(customer_name ORDER BY o.created_at DESC,o.id DESC))[1] AS name
    FROM restaurant_orders o LEFT JOIN table_visits v ON v.id=o.table_visit_id AND v.tenant_id=o.tenant_id AND v.branch_id=o.branch_id
    WHERE o.tenant_id=? AND o.status<>'CANCELLED' AND o.created_at>=now()-interval '365 days'
     AND customer_phone ~ '^[+]91[6-9][0-9]{9}$'
    GROUP BY customer_phone
   ), filtered AS (
    SELECT * FROM grouped WHERE strpos(lower(coalesce(name,'')),lower(?))>0 OR strpos(right(customer_phone,4),?)>0
   ), summary AS (
    SELECT count(*) AS total,count(*) FILTER(WHERE visits>1) AS repeat_groups,coalesce(sum(value),0) AS order_value FROM filtered
   ), paged AS (
    SELECT name,right(customer_phone,4) AS suffix,orders,visits,paid_visits,value,last_at FROM filtered
    ORDER BY last_at DESC,customer_phone LIMIT 50 OFFSET ?
   )
   SELECT summary.*,paged.* FROM summary LEFT JOIN paged ON true ORDER BY last_at DESC NULLS LAST
   """,(r,i)->new DirectoryRow(r.getLong("total"),r.getLong("repeat_groups"),r.getBigDecimal("order_value"),
    r.getString("suffix")==null?null:new CustomerGroup(r.getString("name"),"+91 ••••••"+r.getString("suffix"),r.getLong("orders"),r.getLong("visits"),r.getLong("paid_visits"),r.getBigDecimal("value"),r.getTimestamp("last_at").toInstant())),tenant,search,search,page*50);
  if(rows.isEmpty())return new CustomerDirectory(List.of(),0,0,BigDecimal.ZERO,page,50,365);
  var summary=rows.getFirst();return new CustomerDirectory(rows.stream().map(DirectoryRow::item).filter(Objects::nonNull).toList(),summary.total(),summary.repeat(),summary.value(),page,50,365);
 }
 private record DirectoryRow(long total,long repeat,BigDecimal value,CustomerGroup item){}
 public void audit(UUID tenant,UUID promotion,UUID actor,String action){
  jdbc.update("INSERT INTO promotion_audit(tenant_id,promotion_id,actor_id,action) VALUES(?,?,?,?)",tenant,promotion,actor,action);
 }
 public int setActive(UUID tenantId,UUID promotionId,boolean active){
  return jdbc.update("UPDATE restaurant_promotions SET active=? WHERE id=? AND tenant_id=?",
   active,promotionId,tenantId);
 }
}
