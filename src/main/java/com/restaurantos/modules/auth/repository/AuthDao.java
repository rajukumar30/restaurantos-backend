package com.restaurantos.modules.auth.repository;
import com.restaurantos.modules.auth.entity.AuthUser;
import com.restaurantos.modules.auth.dto.TenantMembership;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
@Repository
public class AuthDao {
 private final JdbcTemplate jdbc;
 public AuthDao(JdbcTemplate jdbc){this.jdbc=jdbc;}
 public List<AuthUser> findByEmail(String email){
  return jdbc.query("SELECT id,name,email,password_hash,status FROM app_users WHERE lower(btrim(email))=lower(btrim(?))",
   (rs,i)->new AuthUser(rs.getObject("id",UUID.class),rs.getString("name"),rs.getString("email"),rs.getString("password_hash"),rs.getString("status")),email);
 }
 public boolean isPlatformAdmin(UUID userId){
  Integer count=jdbc.queryForObject("SELECT COUNT(*) FROM platform_admins WHERE user_id=? AND status='ACTIVE'",Integer.class,userId);
  return count!=null&&count>0;
 }
 public boolean activeUser(UUID userId){
  return Boolean.TRUE.equals(jdbc.queryForObject(
   "SELECT EXISTS(SELECT 1 FROM app_users WHERE id=? AND status='ACTIVE')",Boolean.class,userId));
 }
 public boolean revokedSession(UUID sessionId){
  return Boolean.TRUE.equals(jdbc.queryForObject(
   "SELECT EXISTS(SELECT 1 FROM revoked_workspace_sessions WHERE session_id=?)",Boolean.class,sessionId));
 }
 /** True when the person's password was replaced after this session was issued. */
 public boolean passwordReplacedSince(UUID userId,Instant issuedAt){
  return Boolean.TRUE.equals(jdbc.queryForObject(
   "SELECT EXISTS(SELECT 1 FROM app_users WHERE id=? AND sessions_valid_from>?)",Boolean.class,userId,Timestamp.from(issuedAt)));
 }
 public void revokeSession(UUID sessionId,Instant expiresAt){
  jdbc.update("""
   INSERT INTO revoked_workspace_sessions(session_id,expires_at)
   VALUES (?,GREATEST(?,COALESCE((SELECT absolute_expires_at FROM mobile_refresh_sessions WHERE id=?),?)))
   ON CONFLICT (session_id) DO UPDATE SET expires_at=GREATEST(revoked_workspace_sessions.expires_at,EXCLUDED.expires_at)
   """,sessionId,Timestamp.from(expiresAt),sessionId,Timestamp.from(expiresAt));
  jdbc.update("DELETE FROM revoked_workspace_sessions WHERE expires_at <= CURRENT_TIMESTAMP");
 }
 public java.util.Optional<AuthUser> activeIdentity(UUID userId) {
  return jdbc.query("SELECT id,name,email,password_hash,status FROM app_users WHERE id=? AND status='ACTIVE'",
   (rs,i)->new AuthUser(rs.getObject("id",UUID.class),rs.getString("name"),rs.getString("email"),rs.getString("password_hash"),rs.getString("status")), userId).stream().findFirst();
 }
 public boolean activeWorkspaceMembership(UUID userId, UUID tenantId) {
  return Boolean.TRUE.equals(jdbc.queryForObject("""
   SELECT EXISTS(SELECT 1 FROM tenant_users tu
    JOIN tenants t ON t.id=tu.tenant_id AND t.status='ACTIVE'
    JOIN app_users u ON u.id=tu.user_id AND u.status='ACTIVE'
    JOIN user_roles ur ON ur.tenant_id=tu.tenant_id AND ur.tenant_user_id=tu.id
    WHERE tu.user_id=? AND tu.tenant_id=? AND tu.status='ACTIVE')
   """, Boolean.class, userId, tenantId));
 }
 public List<String> roleKeys(UUID userId,UUID tenantId){
  return jdbc.query("""
   SELECT DISTINCT r.role_key FROM tenant_users tu
   JOIN user_roles ur ON ur.tenant_user_id=tu.id AND ur.tenant_id=tu.tenant_id
   JOIN roles r ON r.id=ur.role_id
   WHERE tu.user_id=? AND tu.tenant_id=? AND tu.status='ACTIVE'
   """,(rs,i)->rs.getString(1),userId,tenantId);
 }
 public record MembershipWithRoles(TenantMembership membership, List<String> roleKeys) {}
 public List<MembershipWithRoles> activeMembershipsWithRoles(UUID userId){
  return jdbc.query("""
   SELECT tu.tenant_id,t.name AS tenant_name,t.subdomain,
          string_agg(DISTINCT r.display_name,', ' ORDER BY r.display_name) AS role_names,
          array_agg(DISTINCT r.role_key) FILTER (WHERE r.role_key IS NOT NULL) AS role_keys
   FROM tenant_users tu
   JOIN tenants t ON t.id=tu.tenant_id AND t.status='ACTIVE'
   LEFT JOIN user_roles ur ON ur.tenant_id=tu.tenant_id AND ur.tenant_user_id=tu.id
   LEFT JOIN roles r ON r.id=ur.role_id
   WHERE tu.user_id=? AND tu.status='ACTIVE'
   GROUP BY tu.tenant_id,t.name,t.subdomain ORDER BY t.name
   """,(rs,i)->{
    java.sql.Array keys=rs.getArray("role_keys");
    List<String> roles=keys==null?List.of():java.util.Arrays.asList((String[])keys.getArray());
    if(keys!=null)keys.free();
    return new MembershipWithRoles(new TenantMembership(rs.getObject("tenant_id",UUID.class),rs.getString("tenant_name"),rs.getString("role_names"),rs.getString("subdomain")),roles);
   },userId);
 }
 public List<TenantMembership> activeMemberships(UUID userId){
  return jdbc.query("""
   SELECT tu.tenant_id,t.name AS tenant_name,t.subdomain,
          string_agg(DISTINCT r.display_name,', ' ORDER BY r.display_name) AS role_names
   FROM tenant_users tu
   JOIN app_users u ON u.id=tu.user_id AND u.status='ACTIVE'
   JOIN tenants t ON t.id=tu.tenant_id AND t.status='ACTIVE'
   LEFT JOIN user_roles ur ON ur.tenant_id=tu.tenant_id AND ur.tenant_user_id=tu.id
   LEFT JOIN roles r ON r.id=ur.role_id
   WHERE tu.user_id=? AND tu.status='ACTIVE'
   GROUP BY tu.tenant_id,t.name,t.subdomain ORDER BY t.name
   """,(rs,i)->new TenantMembership(rs.getObject("tenant_id",UUID.class),rs.getString("tenant_name"),rs.getString("role_names"),rs.getString("subdomain")),userId);
 }
}
