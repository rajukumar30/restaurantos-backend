package com.restaurantos.modules.staff.repository;
import com.restaurantos.modules.orders.repository.OrderStatusGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.*;
@Repository
public class StaffOperationsDao {
 private final JdbcTemplate jdbc;
 public StaffOperationsDao(JdbcTemplate jdbc){this.jdbc=jdbc;}
 private static final String ACTIVE_ASSIGNMENTS = """
   FROM branches b
   JOIN tenants t ON t.id=b.tenant_id AND t.status='ACTIVE'
   JOIN tenant_users tu ON tu.tenant_id=t.id AND tu.user_id=? AND tu.status='ACTIVE'
   JOIN app_users u ON u.id=tu.user_id AND u.status='ACTIVE'
   JOIN user_roles ur ON ur.tenant_id=t.id AND ur.tenant_user_id=tu.id
   JOIN roles r ON r.id=ur.role_id AND r.tenant_id=ur.tenant_id
   WHERE b.tenant_id=? AND b.status='ACTIVE'
   AND (ur.branch_id IS NULL OR (ur.branch_id=b.id AND EXISTS (
     SELECT 1 FROM branch_users bu WHERE bu.tenant_id=t.id AND bu.branch_id=b.id
       AND bu.tenant_user_id=tu.id AND bu.status='ACTIVE'
   )))
   """;

 public List<Map<String,Object>> branches(UUID userId,UUID tenantId){
  return jdbc.queryForList("SELECT DISTINCT b.id,b.name " + ACTIVE_ASSIGNMENTS + """
   AND EXISTS (SELECT 1 FROM role_permissions rp JOIN permissions p ON p.id=rp.permission_id
     WHERE rp.role_id=r.id AND p.permission_key='orders:read')
   ORDER BY b.name,b.id
   """,userId,tenantId);
 }
 public List<String> roles(UUID tenantId,UUID userId,UUID branchId){
  return jdbc.queryForList("SELECT DISTINCT r.role_key " + ACTIVE_ASSIGNMENTS
    + " AND b.id=? ORDER BY r.role_key",String.class,userId,tenantId,branchId);
 }
 public List<String> permissions(UUID tenantId,UUID userId,UUID branchId){
  return jdbc.queryForList("""
   SELECT DISTINCT p.permission_key FROM permissions p JOIN role_permissions rp ON rp.permission_id=p.id
   WHERE rp.role_id IN (
   """ + "SELECT r.id " + ACTIVE_ASSIGNMENTS + " AND b.id=?) ORDER BY p.permission_key",
   String.class,userId,tenantId,branchId);
 }
 public String mode(UUID tenantId,UUID branchId){
  return jdbc.queryForObject("SELECT COALESCE((SELECT service_mode FROM restaurant_branch_service_settings WHERE tenant_id=? AND branch_id=?),'WAITER_CONFIRMED')",String.class,tenantId,branchId);
 }
 public int updateStatus(UUID tenantId,UUID branchId,UUID orderId,String target,String from){
  OrderStatusGuard.lockTable(jdbc,tenantId,branchId,orderId);
  return jdbc.update("""
   UPDATE restaurant_orders SET status=?,updated_at=NOW()
   WHERE tenant_id=? AND branch_id=? AND id=? AND status=?
   """ + OrderStatusGuard.MUTABLE,target,tenantId,branchId,orderId,from);
 }
 public boolean hasStatus(UUID tenantId,UUID branchId,UUID orderId,String status){
  return Boolean.TRUE.equals(jdbc.queryForObject("""
   SELECT EXISTS(SELECT 1 FROM restaurant_orders WHERE tenant_id=? AND branch_id=? AND id=? AND status=?)
   """,Boolean.class,tenantId,branchId,orderId,status));
 }
 public void recordKitchenHandoff(UUID tenantId,UUID branchId,UUID orderId,UUID actorId){
  jdbc.update("""
   INSERT INTO restaurant_order_service_events(tenant_id,branch_id,order_id,actor_id,event_type)
   VALUES(?,?,?,?,'KITCHEN_HANDOFF_SERVED')
   """,tenantId,branchId,orderId,actorId);
 }
}
