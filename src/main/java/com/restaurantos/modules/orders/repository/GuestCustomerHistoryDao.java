package com.restaurantos.modules.orders.repository;
import com.restaurantos.modules.orders.dto.GuestCustomerDto.CustomerOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.*;
@Repository
public class GuestCustomerHistoryDao {
 public record Challenge(String phone,String providerSid){}
 private final JdbcTemplate jdbc;
 public GuestCustomerHistoryDao(JdbcTemplate jdbc){this.jdbc=jdbc;}
 public List<UUID> tenant(String qrToken){
  return jdbc.query("""
   SELECT rt.tenant_id FROM restaurant_tables rt
   JOIN branches b ON b.id=rt.branch_id AND b.tenant_id=rt.tenant_id
   JOIN tenants t ON t.id=rt.tenant_id
   WHERE rt.qr_token=? AND rt.is_active=TRUE AND b.status='ACTIVE' AND t.status='ACTIVE'
   """,(rs,i)->rs.getObject(1,UUID.class),qrToken);
 }
 public List<UUID> pickupTenant(UUID branchId){
  return jdbc.query("""
   SELECT b.tenant_id FROM branches b JOIN tenants t ON t.id=b.tenant_id
   WHERE b.id=? AND b.status='ACTIVE' AND t.status='ACTIVE' AND t.service_type='SELF_SERVICE_DINE_IN'
   """,(rs,i)->rs.getObject(1,UUID.class),branchId);
 }
 public int recentChallengesForPhone(String phone){
  return jdbc.queryForObject("""
   SELECT COUNT(*) FROM guest_otp_challenges WHERE phone=? AND created_at>NOW()-INTERVAL '1 hour'
   """,Integer.class,phone);
 }
 public int recentChallenges(UUID tenantId,String phone){
  Integer count=jdbc.queryForObject("""
   SELECT COUNT(*) FROM guest_otp_challenges
   WHERE tenant_id=? AND phone=? AND created_at>NOW()-INTERVAL '1 hour'
   """,Integer.class,tenantId,phone);
  return count==null?0:count;
 }
 public void lockChallengeRequests(String phone){
  jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
   (rs,i)->rs.getObject(1), "guest-history:" + phone);
 }
 public void consumePrior(UUID tenantId,String phone){
  jdbc.update("""
   UPDATE guest_otp_challenges SET consumed_at=NOW()
   WHERE tenant_id=? AND phone=? AND consumed_at IS NULL
   """,tenantId,phone);
 }
 public void createChallenge(UUID challengeId,UUID tenantId,String phone,String providerSid){
  jdbc.update("""
   INSERT INTO guest_otp_challenges(id,tenant_id,phone,provider_sid,expires_at)
   VALUES(?,?,?,?,NOW()+INTERVAL '5 minutes')
   """,challengeId,tenantId,phone,providerSid);
 }
 public List<Challenge> incrementAndReadChallenge(UUID challengeId,UUID tenantId){
  return jdbc.query("""
   UPDATE guest_otp_challenges SET attempts=attempts+1
   WHERE id=? AND tenant_id=? AND consumed_at IS NULL AND expires_at>NOW() AND attempts<5
   RETURNING phone,provider_sid
   """,(rs,i)->new Challenge(rs.getString(1),rs.getString(2)),challengeId,tenantId);
 }
 public void consumeChallenge(UUID challengeId){
  jdbc.update("UPDATE guest_otp_challenges SET consumed_at=NOW() WHERE id=?",challengeId);
 }
 public void createSession(String tokenHash,UUID tenantId,String phone,boolean providerVerified){
  jdbc.update("""
   INSERT INTO guest_customer_sessions(token_hash,tenant_id,phone,provider_verified,expires_at)
   VALUES(?,?,?,?,NOW()+INTERVAL '7 days')
   """,tokenHash,tenantId,phone,providerVerified);
 }
 public List<String> sessionPhones(String tokenHash,UUID tenantId,boolean providerVerified){
  return jdbc.query("""
   SELECT phone FROM guest_customer_sessions
   WHERE token_hash=? AND tenant_id=? AND expires_at>NOW() AND provider_verified=?
   """,(rs,i)->rs.getString(1),tokenHash,tenantId,providerVerified);
 }
 public void revokeSession(String tokenHash,UUID tenantId){
  jdbc.update("DELETE FROM guest_customer_sessions WHERE token_hash=? AND tenant_id=?",tokenHash,tenantId);
 }
 public UUID account(UUID tenantId,String phoneKey){
  return jdbc.queryForObject("""
   INSERT INTO guest_history_accounts(id,tenant_id,phone_key) VALUES(?,?,?)
   ON CONFLICT (tenant_id,phone_key) DO UPDATE SET phone_key=EXCLUDED.phone_key RETURNING id
   """,UUID.class,UUID.randomUUID(),tenantId,phoneKey);
 }
 public List<CustomerOrder> pickupOrders(UUID tenantId,String phoneKey){
  return jdbc.query("""
   SELECT o.id, o.pickup_number, o.amount_paise, o.paid_at, b.name,
     CASE WHEN bool_and(i.status='COLLECTED') THEN 'COLLECTED'
          WHEN bool_and(i.status<>'PREPARING') THEN 'READY' ELSE 'PREPARING' END
   FROM guest_history_accounts a
   JOIN pickup_orders o ON o.tenant_id=a.tenant_id AND o.history_account_id=a.id
   JOIN branches b ON b.id=o.branch_id AND b.tenant_id=o.tenant_id
   JOIN pickup_items i ON i.order_id=o.id
   WHERE a.tenant_id=? AND a.phone_key=? AND o.paid_at IS NOT NULL
   GROUP BY o.id,b.name ORDER BY o.paid_at DESC,o.id DESC LIMIT 100
   """,(rs,i)->new CustomerOrder(rs.getObject(1,UUID.class),
     "P%03d".formatted(rs.getLong(2)),rs.getString(6),java.math.BigDecimal.valueOf(rs.getLong(3),2),
     rs.getTimestamp(4).toInstant(),rs.getString(5)),tenantId,phoneKey);
 }
 public List<CustomerOrder> orders(UUID tenantId,String phone){
  return jdbc.query("""
   SELECT o.id,o.order_number,o.status,o.total_amount,o.created_at,rt.display_name
   FROM restaurant_orders o
   JOIN restaurant_tables rt ON rt.id=o.table_id AND rt.tenant_id=o.tenant_id
   WHERE o.tenant_id=? AND o.customer_phone=?
   ORDER BY o.created_at DESC LIMIT 100
   """,(rs,i)->new CustomerOrder(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),
    rs.getBigDecimal(4),rs.getTimestamp(5).toInstant(),rs.getString(6)),tenantId,phone);
 }
}
