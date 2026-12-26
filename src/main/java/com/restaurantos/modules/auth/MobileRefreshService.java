package com.restaurantos.modules.auth;

import com.restaurantos.modules.auth.dto.LoginResponse;
import com.restaurantos.modules.auth.dto.TenantMembership;
import com.restaurantos.modules.auth.repository.AuthDao;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** Opaque, tenant-bound rotating mobile credentials. No password or raw refresh token is persisted. */
@Service
public class MobileRefreshService {
    private final JdbcTemplate jdbc;
    private final AuthDao auth;
    private final WorkspaceIdentityService workspaces;
    private final JwtService jwt;
    private final byte[] rotationKey;
    private final SecureRandom random = new SecureRandom();

    public MobileRefreshService(JdbcTemplate jdbc, AuthDao auth, WorkspaceIdentityService workspaces, JwtService jwt,
        @Value("${restaurantos.security.jwt-secret}") String secret) {
        this.jdbc=jdbc; this.auth=auth; this.workspaces=workspaces; this.jwt=jwt;
        this.rotationKey=secret.getBytes(StandardCharsets.UTF_8);
    }
    public record MobileSession(String accessToken,String tokenType,UUID userId,String name,String email,
        List<String> authorities,List<TenantMembership> memberships,String refreshToken) {
        @Override public String toString(){return "MobileSession[credentials=REDACTED]";}
    }
    private record Stored(UUID id,UUID user,UUID tenant,String label,String passwordDigest,String currentHash,
        String previousHash,String requestId,Instant idle,Instant absolute) {}
    private static ResponseStatusException invalid(){return new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Mobile sign-in required");}
    private static String digest(String s){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException("Digest unavailable",e);}
    }
    private String next(String token,String requestId){
        try{
            Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(rotationKey,"HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(
                ("orvilo-mobile-refresh-v1:"+token+":"+requestId).getBytes(StandardCharsets.US_ASCII)));
        }catch(Exception e){throw new IllegalStateException("Rotation unavailable",e);}
    }
    @Transactional
    public MobileSession create(LoginResponse selected,UUID sourceId){
        if(selected.memberships().size()!=1 || auth.revokedSession(sourceId) || auth.isPlatformAdmin(selected.userId()))throw invalid();
        var membership=selected.memberships().getFirst();
        var user=auth.activeIdentity(selected.userId()).orElseThrow(MobileRefreshService::invalid);
        Instant now=Instant.now(), absolute=now.plus(365,ChronoUnit.DAYS);
        byte[] bytes=new byte[32];random.nextBytes(bytes);
        String token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        // Use the identity family as the source so existing centralized logout revokes all issued access JWTs.
        jdbc.update("DELETE FROM mobile_refresh_sessions WHERE absolute_expires_at<=CURRENT_TIMESTAMP OR idle_expires_at<=CURRENT_TIMESTAMP");
        int inserted=jdbc.update("""
            INSERT INTO mobile_refresh_sessions(id,user_id,tenant_id,tenant_label,password_digest,current_hash,idle_expires_at,absolute_expires_at)
            VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(id) DO NOTHING
            """,sourceId,user.id(),membership.tenantId(),membership.subdomain(),digest(user.passwordHash()),digest(token),
            Timestamp.from(now.plus(90,ChronoUnit.DAYS)),Timestamp.from(absolute));
        if(inserted!=1)throw new ResponseStatusException(HttpStatus.CONFLICT,"Sign in again to initialize this device");
        return issue(user.id(),user.name(),user.email(),membership,sourceId,absolute,token);
    }
    private Stored find(String hash){
        return jdbc.query("""
            SELECT id,user_id,tenant_id,tenant_label,password_digest,current_hash,previous_hash,last_request_id,idle_expires_at,absolute_expires_at
            FROM mobile_refresh_sessions WHERE current_hash=? OR previous_hash=? FOR UPDATE
            """,(r,i)->new Stored(r.getObject("id",UUID.class),r.getObject("user_id",UUID.class),r.getObject("tenant_id",UUID.class),
            r.getString("tenant_label"),r.getString("password_digest"),r.getString("current_hash"),r.getString("previous_hash"),
            r.getString("last_request_id"),r.getTimestamp("idle_expires_at").toInstant(),r.getTimestamp("absolute_expires_at").toInstant()),hash,hash)
            .stream().findFirst().orElseThrow(MobileRefreshService::invalid);
    }
    @Transactional
    public MobileSession renew(String token,String requestId){
        String hash=digest(token);var row=find(hash);Instant now=Instant.now();
        if(!row.idle().isAfter(now)||!row.absolute().isAfter(now)||auth.revokedSession(row.id()))throw invalid();
        var user=auth.activeIdentity(row.user()).orElseThrow(MobileRefreshService::invalid);
        if(!row.passwordDigest().equals(digest(user.passwordHash()))||auth.isPlatformAdmin(user.id()))throw invalid();
        TenantMembership membership;
        try{membership=workspaces.requireMembership(row.user(),row.tenant(),row.label());}
        catch(ResponseStatusException ex){if(ex.getStatusCode()==HttpStatus.FORBIDDEN)throw invalid();throw ex;}
        String successor=next(token,requestId),nextHash=digest(successor);
        if(hash.equals(row.currentHash())){
            Instant idle=now.plus(90,ChronoUnit.DAYS);if(idle.isAfter(row.absolute()))idle=row.absolute();
            jdbc.update("""
                UPDATE mobile_refresh_sessions SET previous_hash=current_hash,current_hash=?,last_request_id=?,idle_expires_at=? WHERE id=?
                """,nextHash,requestId,Timestamp.from(idle),row.id());
        }else if(!requestId.equals(row.requestId())||!nextHash.equals(row.currentHash()))throw invalid();
        // Replaying the same persisted request after a lost response returns the same successor.
        return issue(user.id(),user.name(),user.email(),membership,row.id(),row.absolute(),successor);
    }
    @Transactional
    public void revoke(String token){
        String hash=digest(token);
        var list=jdbc.query("SELECT id,absolute_expires_at FROM mobile_refresh_sessions WHERE current_hash=? OR previous_hash=? FOR UPDATE",
            (r,i)->new JwtService.Session(r.getObject("id",UUID.class),r.getTimestamp("absolute_expires_at").toInstant()),hash,hash);
        for(var row:list){auth.revokeSession(row.id(),row.expiresAt());jdbc.update("DELETE FROM mobile_refresh_sessions WHERE id=?",row.id());}
    }
    private MobileSession issue(UUID id,String name,String email,TenantMembership membership,UUID family,Instant absolute,String token){
        var source=new JwtService.Session(family,absolute);
        return new MobileSession(jwt.issueWorkspace(id,email,new WorkspaceScope(membership.tenantId(),false,family),source,null),
            "Bearer",id,name,email,List.of("TENANT_USER"),List.of(membership),token);
    }
}
