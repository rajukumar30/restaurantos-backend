package com.restaurantos.modules.orders.repository;
import com.restaurantos.modules.gst.GstAmounts;
import com.restaurantos.modules.gst.GstDao;
import com.restaurantos.modules.orders.entity.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.*;
import java.math.BigDecimal;
@Repository
public class OrderPlacementDao {
 private final JdbcTemplate jdbc;private final GstDao gst;
 public OrderPlacementDao(JdbcTemplate jdbc){this.jdbc=jdbc;this.gst=new GstDao(jdbc);}
 public List<QrTable> findActiveTable(String qrToken){
  return jdbc.query("""
   SELECT rt.id AS table_id,rt.tenant_id,rt.branch_id,rt.display_name
   FROM restaurant_tables rt
   JOIN branches b ON b.id=rt.branch_id AND b.tenant_id=rt.tenant_id
   JOIN tenants t ON t.id=rt.tenant_id
   WHERE rt.qr_token=? AND rt.is_active=TRUE AND b.status='ACTIVE' AND t.status='ACTIVE' AND t.service_type='TABLE_SERVICE'
   """,(rs,row)->new QrTable(rs.getObject("table_id",UUID.class),rs.getObject("tenant_id",UUID.class),
    rs.getObject("branch_id",UUID.class),rs.getString("display_name")),qrToken);
 }
 public List<ValidatedOrderLine> findAvailableItem(UUID tenantId,UUID branchId,UUID itemId,int quantity){
  return jdbc.query("""
   SELECT mi.id,mi.name,COALESCE(bmi.price_override,mi.base_price) AS price
   FROM menu_items mi
   JOIN menu_categories mc ON mc.tenant_id=mi.tenant_id AND mc.id=mi.category_id
   JOIN branch_menu_items bmi ON bmi.tenant_id=mi.tenant_id AND bmi.menu_item_id=mi.id
   WHERE mi.tenant_id=? AND mi.id=? AND bmi.branch_id=?
    AND mi.is_active=TRUE AND mc.is_active=TRUE AND bmi.is_available=TRUE
   """,(rs,row)->new ValidatedOrderLine(rs.getObject("id",UUID.class),
    rs.getString("name"),rs.getBigDecimal("price"),quantity),tenantId,itemId,branchId);
 }
 public List<ValidatedOrderLine> findAvailableItems(UUID tenantId,UUID branchId,Map<UUID,Integer> quantities){
  if(quantities.isEmpty())return List.of();
  String placeholders=String.join(",",Collections.nCopies(quantities.size(),"?"));
  List<Object> args=new ArrayList<>();
  args.add(tenantId);args.add(branchId);args.addAll(quantities.keySet());
  return jdbc.query("""
   SELECT mi.id,mi.name,COALESCE(bmi.price_override,mi.base_price) AS price
   FROM menu_items mi
   JOIN menu_categories mc ON mc.tenant_id=mi.tenant_id AND mc.id=mi.category_id
   JOIN branch_menu_items bmi ON bmi.tenant_id=mi.tenant_id AND bmi.menu_item_id=mi.id
   WHERE mi.tenant_id=? AND bmi.branch_id=?
    AND mi.is_active=TRUE AND mc.is_active=TRUE AND bmi.is_available=TRUE
    AND mi.id IN (
   """+placeholders+")",(rs,row)->{
    UUID id=rs.getObject("id",UUID.class);
    return new ValidatedOrderLine(id,rs.getString("name"),rs.getBigDecimal("price"),quantities.get(id));
   },args.toArray());
 }
 public void createOrderItems(UUID tenantId,UUID orderId,List<ValidatedOrderLine> lines){
  List<Object[]> rows=lines.stream().map(line->new Object[]{tenantId,orderId,line.menuItemId(),line.itemName(),line.quantity(),line.unitPrice(),line.unitPrice().multiply(BigDecimal.valueOf(line.quantity()))}).toList();
  jdbc.batchUpdate("""
   INSERT INTO restaurant_order_items
    (tenant_id,order_id,menu_item_id,item_name,quantity,unit_price,line_total)
   VALUES(?,?,?,?,?,?,?)
   """,rows);
 }
 public void lockTable(UUID tableId){
  jdbc.queryForObject("SELECT id FROM restaurant_tables WHERE id=? AND is_active=TRUE FOR UPDATE",UUID.class,tableId);
 }
 public List<UUID> activeVisits(QrTable table){
  return jdbc.query("""
   SELECT id FROM table_visits
   WHERE tenant_id=? AND branch_id=? AND table_id=?
    AND status IN ('OPEN','PAYMENT_PENDING','PAID') FOR UPDATE
   """,(rs,row)->rs.getObject(1,UUID.class),table.tenantId(),table.branchId(),table.tableId());
 }
 public String visitStatus(UUID visitId){
  return jdbc.queryForObject("SELECT status FROM table_visits WHERE id=?",String.class,visitId);
 }
 public void createVisit(UUID visitId,QrTable table,String billNumber){
  jdbc.update("""
   INSERT INTO table_visits(id,tenant_id,branch_id,table_id,bill_number,status)
   VALUES(?,?,?,?,?,'OPEN')
   """,visitId,table.tenantId(),table.branchId(),table.tableId(),billNumber);
 }
 public List<Map<String,Object>> findSubmission(QrTable table,String key){
  return jdbc.queryForList("""
   SELECT id AS "orderId",order_number AS "orderNumber",total_amount AS "totalAmount",
          status,request_hash AS "requestHash",table_visit_id AS "visitId"
   FROM restaurant_orders
   WHERE tenant_id=? AND branch_id=? AND table_id=? AND idempotency_key=?
   """,table.tenantId(),table.branchId(),table.tableId(),key);
 }
 public String createOrder(UUID orderId,String orderNumber,QrTable table,UUID visitId,
                         String name,String phone,String notes,BigDecimal total,String key,String requestHash){
  String status=jdbc.queryForObject("""
   INSERT INTO restaurant_orders
    (id,tenant_id,branch_id,table_id,order_number,customer_name,notes,total_amount,customer_phone,table_visit_id,idempotency_key,request_hash,status)
   VALUES(?,?,?,?,?,?,?,?,?,?,?,?,CASE WHEN ? > 0 AND EXISTS(
     SELECT 1 FROM branch_checkout_settings WHERE tenant_id=? AND branch_id=? AND pay_before_preparation
   ) THEN 'AWAITING_PAYMENT' ELSE 'NEW' END)
   RETURNING status
   """,String.class,orderId,table.tenantId(),table.branchId(),table.tableId(),orderNumber,name,notes,total,phone,visitId,key,requestHash,
   total,table.tenantId(),table.branchId());
  gst.attachToVisit(table.tenantId(),table.branchId(),visitId,orderId);
  return status;
 }
 /** GST to collect with an order that is paid before preparation; null when none is added. */
 public BigDecimal addPrepaidGst(QrTable table,UUID visitId,UUID orderId,BigDecimal total){
  return gst.forVisit(table.tenantId(),visitId).filter(p->p.taxAdded()).map(p->{
   var tax=GstAmounts.rupees(GstAmounts.added(GstAmounts.paise(total),p.rate()).tax());
   jdbc.update("UPDATE restaurant_orders SET total_amount=total_amount+?,gst_tax=? WHERE tenant_id=? AND id=? AND gst_tax IS NULL",tax,tax,table.tenantId(),orderId);
   return tax;
  }).orElse(null);
 }
 public void requestCoupon(QrTable table,UUID order,String code){
  if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 "+com.restaurantos.modules.growth.repository.PromotionAvailability.FROM+" AND p.code=?)",Boolean.class,table.branchId(),table.tenantId(),code)))throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"Coupon is unavailable or expired. Remove it to continue ordering.");
  jdbc.update("UPDATE restaurant_orders SET requested_coupon=? WHERE tenant_id=? AND branch_id=? AND id=?",code,table.tenantId(),table.branchId(),order);
 }
 public void createOrderItem(UUID tenantId,UUID orderId,ValidatedOrderLine line){
  jdbc.update("""
   INSERT INTO restaurant_order_items
    (tenant_id,order_id,menu_item_id,item_name,quantity,unit_price,line_total)
   VALUES(?,?,?,?,?,?,?)
   """,tenantId,orderId,line.menuItemId(),line.itemName(),line.quantity(),
   line.unitPrice(),line.unitPrice().multiply(BigDecimal.valueOf(line.quantity())));
 }
}
