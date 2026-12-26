package com.restaurantos.modules.onboarding.service.impl;
import com.restaurantos.modules.onboarding.dto.EarlyAccessDto.*;
import com.restaurantos.modules.onboarding.repository.EarlyAccessDao;
import com.restaurantos.modules.onboarding.service.EarlyAccessService;
import com.restaurantos.modules.platform.dto.RestaurantOnboardingDto.CreateRestaurantRequest;
import com.restaurantos.modules.platform.dto.PlatformSubscriptionDto.Assign;
import com.restaurantos.modules.platform.service.RestaurantOnboardingService;
import com.restaurantos.modules.platform.service.PlatformSubscriptionService;
import org.springframework.security.core.Authentication;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
@Service
public class EarlyAccessServiceImpl implements EarlyAccessService{
 private final EarlyAccessDao dao;private final RestaurantOnboardingService restaurants;private final PlatformSubscriptionService subscriptions;
 private final SecureRandom random=new SecureRandom();
 public EarlyAccessServiceImpl(EarlyAccessDao dao,RestaurantOnboardingService restaurants,PlatformSubscriptionService subscriptions){this.dao=dao;this.restaurants=restaurants;this.subscriptions=subscriptions;}
 @Transactional(readOnly=true) public Catalogue catalogue(){return new Catalogue(dao.settings(false).acceptingApplications(),dao.plans());}
 @Transactional public void apply(Apply r){
  if(!dao.settings(true).acceptingApplications())throw error(HttpStatus.SERVICE_UNAVAILABLE,"Early access applications are paused.");
  String email=r.email().trim().toLowerCase(Locale.ROOT);
  // Same response for duplicates and existing accounts, preventing email enumeration.
  if(dao.emailExists(email)||dao.accountExists(email))return;
  if(dao.dailyApplications()>=100)throw error(HttpStatus.TOO_MANY_REQUESTS,"Applications are temporarily full. Please try again later.");
  Plan plan=dao.activePlan(r.planId()).orElseThrow(()->error(HttpStatus.BAD_REQUEST,"Select an available subscription plan."));
  dao.insert(r,email,price(plan,r.billingCycle()));
 }
 @Transactional(readOnly=true) public List<Application> list(int page){return dao.list(Math.max(0,Math.min(200,page))*50);}
 @Transactional(readOnly=true) public Settings settings(){return dao.settings(false);}
 @Transactional public Settings update(SettingsUpdate r){dao.settings(true);dao.update(r);return dao.settings(false);}
 @Transactional public Invitation invite(UUID id,Invite r,Authentication auth){
  if(auth==null||!(auth.getPrincipal() instanceof UUID actor))throw error(HttpStatus.UNAUTHORIZED,"Authentication required.");
  Settings settings=dao.settings(true);
  Application a=dao.lock(id).orElseThrow(()->error(HttpStatus.NOT_FOUND,"Application not found."));
  if(!Set.of("PENDING","INVITED").contains(a.status()))throw error(HttpStatus.CONFLICT,"Application is not eligible for an invitation.");
  if(dao.usedSlots(id)>=settings.maxActiveRestaurants())throw error(HttpStatus.CONFLICT,"Pilot capacity reached. Increase capacity only after load testing.");
  Plan plan=checkPlan(a);
  Integer days=r.trialDays();
  if(price(plan,a.billingCycle())>0&&days==null)throw error(HttpStatus.BAD_REQUEST,"Choose a complimentary pilot trial before inviting a paid-plan applicant.");
  if(dao.accountExists(a.email()))throw error(HttpStatus.CONFLICT,"Owner account already exists. Use manual onboarding.");
  byte[] bytes=new byte[32];random.nextBytes(bytes);String token=HexFormat.of().formatHex(bytes);Instant expires=Instant.now().plus(Duration.ofHours(48));
  dao.invite(id,hash(token),expires,actor,days);
  return new Invitation(token,expires);
 }
 @Transactional public void reject(UUID id){dao.settings(true);Application a=dao.lock(id).orElseThrow(()->error(HttpStatus.NOT_FOUND,"Application not found."));if(!Set.of("PENDING","INVITED").contains(a.status()))throw error(HttpStatus.CONFLICT,"Application cannot be rejected.");dao.reject(id);}
 @Transactional(readOnly=true) public InvitationDetails details(InvitationProof r){
  var proof=dao.invitation(hash(r.token()),false).orElseThrow(()->error(HttpStatus.BAD_REQUEST,"Invitation is invalid or expired."));
  Application a=proof.application();
  return new InvitationDetails(a.restaurantName(),a.email(),a.planName(),a.billingCycle(),a.quotedPricePaise(),proof.trialDays(),a.inviteExpiresAt());
 }
 @Transactional public Registered register(Redeem r){
  if(r.password().getBytes(StandardCharsets.UTF_8).length>72)throw error(HttpStatus.BAD_REQUEST,"Password must be at most 72 UTF-8 bytes.");
  Settings settings=dao.settings(true);
  var proof=dao.redeem(hash(r.token())).orElseThrow(()->error(HttpStatus.BAD_REQUEST,"Invitation is invalid or expired."));
  Application a=proof.application();
  if(dao.usedSlots(a.id())>=settings.maxActiveRestaurants())throw error(HttpStatus.CONFLICT,"Pilot capacity reached. Contact Orvilo.");
  Plan plan=checkPlan(a);
  if(dao.accountExists(a.email()))throw error(HttpStatus.CONFLICT,"Account already exists. Contact Orvilo.");
  var created=restaurants.create(new CreateRestaurantRequest(a.restaurantName(),r.branchName(),a.ownerName(),a.email(),r.password(),a.phone(),a.phone(),null));
  LocalDate start=LocalDate.now(ZoneOffset.UTC),end=proof.trialDays()==null?null:start.plusDays(proof.trialDays()-1);
  // Paid plans are only provisioned as explicit, time-bounded complimentary pilots. No auto-renewal or charge.
  if(price(plan,a.billingCycle())>0&&end==null)throw error(HttpStatus.CONFLICT,"Paid plan requires an approved pilot trial.");
  subscriptions.assign(new Assign(created.tenantId(),a.planId(),a.billingCycle(),start,end,end),new UsernamePasswordAuthenticationToken(proof.approvedBy(),null,List.of()));
  dao.complete(a.id(),created.tenantId());return new Registered(created.tenantId(),created.branchId(),created.subdomain());
 }
 private Plan checkPlan(Application a){Plan p=dao.activePlan(a.planId()).orElseThrow(()->error(HttpStatus.CONFLICT,"Selected plan is no longer active. Contact Orvilo."));if(price(p,a.billingCycle())!=a.quotedPricePaise())throw error(HttpStatus.CONFLICT,"Selected plan price changed. Contact Orvilo.");return p;}
 private static long price(Plan p,String cycle){return "ANNUAL".equals(cycle)?p.annualPricePaise():p.monthlyPricePaise();}
 private static ResponseStatusException error(HttpStatus s,String msg){return new ResponseStatusException(s,msg);}
 static String hash(String token){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
}
