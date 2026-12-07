package com.restaurantos.modules.onboarding.repository;
import com.restaurantos.modules.onboarding.dto.EarlyAccessDto.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.*;
import java.util.*;
import java.time.Instant;
@Repository
public class EarlyAccessDao{
 private final JdbcTemplate jdbc;
 public EarlyAccessDao(JdbcTemplate jdbc){this.jdbc=jdbc;}
 public Settings settings(boolean lock){return jdbc.queryForObject("SELECT accepting_applications,max_active_restaurants FROM onboarding_settings WHERE id=1"+(lock?" FOR UPDATE":""),(r,i)->new Settings(r.getBoolean(1),r.getInt(2)));}
 public void update(SettingsUpdate s){jdbc.update("UPDATE onboarding_settings SET accepting_applications=?,max_active_restaurants=? WHERE id=1",s.acceptingApplications(),s.maxActiveRestaurants());}
 private Plan plan(ResultSet r,int i)throws SQLException{return new Plan(r.getObject("id",UUID.class),r.getString("name"),r.getString("description"),r.getLong("monthly_price_paise"),r.getLong("annual_price_paise"));}
 public List<Plan> plans(){return jdbc.query("SELECT id,name,description,monthly_price_paise,annual_price_paise FROM platform_subscription_plans WHERE status='ACTIVE' ORDER BY monthly_price_paise,name LIMIT 50",this::plan);}
 public Optional<Plan> activePlan(UUID id){return jdbc.query("SELECT id,name,description,monthly_price_paise,annual_price_paise FROM platform_subscription_plans WHERE id=? AND status='ACTIVE' FOR SHARE",this::plan,id).stream().findFirst();}
 public int dailyApplications(){return jdbc.queryForObject("SELECT count(*)::int FROM onboarding_applications WHERE created_at>now()-interval '24 hours'",Integer.class);}
 public boolean emailExists(String email){return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM onboarding_applications WHERE email=?)",Boolean.class,email));}
 public boolean accountExists(String email){return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM app_users WHERE lower(btrim(email))=lower(btrim(?)))",Boolean.class,email));}
 public void insert(Apply r,String email,long price){jdbc.update("""
 INSERT INTO onboarding_applications(restaurant_name,owner_name,email,phone,city,restaurant_type,branches,plan_id,billing_cycle,quoted_price_paise)
 VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT(email) DO NOTHING
 """,r.restaurantName().trim(),r.ownerName().trim(),email,r.phone().trim(),r.city().trim(),r.restaurantType(),r.branches(),r.planId(),r.billingCycle(),price);}
 private static final String SELECT="""
 SELECT a.*,p.name AS plan_name FROM onboarding_applications a JOIN platform_subscription_plans p ON p.id=a.plan_id
 """;
 private Application row(ResultSet r,int i)throws SQLException{
  Timestamp expiry=r.getTimestamp("invite_expires_at");
  return new Application(r.getObject("id",UUID.class),r.getString("restaurant_name"),r.getString("owner_name"),r.getString("email"),r.getString("phone"),r.getString("city"),r.getString("restaurant_type"),r.getInt("branches"),r.getObject("plan_id",UUID.class),r.getString("plan_name"),r.getString("billing_cycle"),r.getLong("quoted_price_paise"),r.getString("status"),r.getTimestamp("created_at").toInstant(),expiry==null?null:expiry.toInstant(),r.getObject("tenant_id",UUID.class));
 }
 public List<Application> list(int offset){return jdbc.query(SELECT+" ORDER BY a.created_at DESC,a.id DESC LIMIT 50 OFFSET ?",this::row,offset);}
 public Optional<Application> lock(UUID id){return jdbc.query(SELECT+" WHERE a.id=? FOR UPDATE OF a",this::row,id).stream().findFirst();}
 public record Redemption(Application application,UUID approvedBy,Integer trialDays){}
 public Optional<Redemption> redeem(String hash){return invitation(hash,true);}
 public Optional<Redemption> invitation(String hash,boolean lock){return jdbc.query(SELECT+" WHERE a.invite_hash=? AND a.status='INVITED' AND a.invite_expires_at>now()"+(lock?" FOR UPDATE OF a":""),(r,i)->new Redemption(row(r,i),r.getObject("approved_by",UUID.class),r.getObject("trial_days",Integer.class)),hash).stream().findFirst();}
 public int usedSlots(UUID exclude){return jdbc.queryForObject("""
 SELECT ((SELECT count(*) FROM tenants WHERE status='ACTIVE')+
 (SELECT count(*) FROM onboarding_applications WHERE status='INVITED' AND invite_expires_at>now() AND id<>?))::int
 """,Integer.class,exclude);}
 public void invite(UUID id,String hash,Instant expires,UUID actor,Integer days){jdbc.update("UPDATE onboarding_applications SET status='INVITED',invite_hash=?,invite_expires_at=?,approved_by=?,trial_days=?,updated_at=now() WHERE id=?",hash,Timestamp.from(expires),actor,days,id);}
 public void reject(UUID id){jdbc.update("UPDATE onboarding_applications SET status='REJECTED',invite_hash=NULL,invite_expires_at=NULL,updated_at=now() WHERE id=? AND status IN ('PENDING','INVITED')",id);}
 public void complete(UUID id,UUID tenant){jdbc.update("UPDATE onboarding_applications SET status='ONBOARDED',tenant_id=?,invite_hash=NULL,invite_expires_at=NULL,updated_at=now() WHERE id=?",tenant,id);}
}
