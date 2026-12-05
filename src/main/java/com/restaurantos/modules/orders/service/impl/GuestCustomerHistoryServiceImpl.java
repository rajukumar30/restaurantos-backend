package com.restaurantos.modules.orders.service.impl;
import com.restaurantos.modules.orders.dto.GuestCustomerDto.*;
import com.restaurantos.modules.orders.repository.GuestCustomerHistoryDao;
import com.restaurantos.modules.orders.service.GuestCustomerHistoryService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.*;
import java.time.Instant;
import java.util.*;
@Service
public class GuestCustomerHistoryServiceImpl implements GuestCustomerHistoryService {
 private static final String DEMO_CODE="123456";
 private final GuestCustomerHistoryDao dao;
 private final SecureRandom random=new SecureRandom();
 private final boolean demoEnabled;
 private final GuestSmsVerification sms;
 private final byte[] lookupKey;
 public GuestCustomerHistoryServiceImpl(GuestCustomerHistoryDao dao,
  @Value("${restaurantos.customer-auth.demo-otp-enabled:false}") boolean requested, Environment environment,GuestSmsVerification sms,
  @Value("${restaurantos.customer-auth.lookup-key:}") String lookupKey){
  this.dao=dao;
  this.sms=sms;
  this.lookupKey=lookupKey.isBlank()?null:Base64.getDecoder().decode(lookupKey);
  if(this.lookupKey!=null&&this.lookupKey.length!=32)throw new IllegalArgumentException("Guest history lookup key must contain 32 bytes");
  this.demoEnabled=requested && environment.acceptsProfiles(Profiles.of("local & !prod & !production & !staging"));
 }
 private UUID tenant(String qrToken){
  List<UUID> ids=isPickup(qrToken)?dao.pickupTenant(UUID.fromString(qrToken.substring(7))):dao.tenant(qrToken);
  if(ids.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Invalid restaurant QR");
  return ids.getFirst();
 }
 private boolean isPickup(String scope){return scope.startsWith("pickup:");}
 @Override public boolean available(){return sms.configured()?lookupKey!=null:demoEnabled;}
 private void requireVerification(){
  if(!available())throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"SMS verification is not configured");
 }
 @Override @Transactional
 public OtpRequested request(String qrToken,PhoneRequest body){
  requireVerification();
  UUID tenantId=tenant(qrToken);
  dao.lockChallengeRequests(body.phone());
  if(dao.recentChallenges(tenantId,body.phone())>=3||dao.recentChallengesForPhone(body.phone())>=6)
   throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Try again in an hour");
  dao.consumePrior(tenantId,body.phone());
  UUID id=UUID.randomUUID();
  String sid=sms.configured()?sms.start(body.phone()):null;
  dao.createChallenge(id,tenantId,body.phone(),sid);
  return new OtpRequested(id,300,sid==null?DEMO_CODE:null);
 }
 // A wrong code consumes an attempt even though the HTTP request returns 401.
 @Override @Transactional(noRollbackFor=IncorrectVerificationCode.class)
 public VerifiedSession verify(String qrToken,VerifyRequest body){
  requireVerification();
  UUID tenantId=tenant(qrToken);
  var challenges=dao.incrementAndReadChallenge(body.challengeId(),tenantId);
  if(challenges.isEmpty())
   throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Challenge expired or invalid");
  var challenge=challenges.getFirst();
  boolean providerVerified=sms.configured();
  boolean approved=providerVerified
   ? challenge.providerSid()!=null&&sms.approved(challenge.providerSid(),challenge.phone(),body.code())
   : challenge.providerSid()==null&&MessageDigest.isEqual(DEMO_CODE.getBytes(StandardCharsets.UTF_8),body.code().getBytes(StandardCharsets.UTF_8));
  if(!approved)throw new IncorrectVerificationCode();
  dao.consumeChallenge(body.challengeId());
  byte[] secret=new byte[32];random.nextBytes(secret);
  String token=HexFormat.of().formatHex(secret);
  dao.createSession(sha256(token),tenantId,challenge.phone(),providerVerified);
  return new VerifiedSession(token,challenge.phone(),Instant.now().plusSeconds(604800));
 }
 @Override @Transactional(readOnly=true)
 public List<CustomerOrder> orders(String qrToken,String authorization){
  requireVerification();
  UUID tenantId=tenant(qrToken);
  String token=sessionHash(authorization);
  List<String> phones=dao.sessionPhones(token,tenantId,sms.configured());
  if(phones.isEmpty())throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Session expired");
  return isPickup(qrToken)?dao.pickupOrders(tenantId,phoneKey(tenantId,phones.getFirst())):dao.orders(tenantId,phones.getFirst());
 }
 @Override @Transactional
 public void revoke(String qrToken,String authorization){
  dao.revokeSession(sessionHash(authorization),tenant(qrToken));
 }
 @Override @Transactional
 public UUID accountForPickup(UUID branch,String phone,String authorization){
  if(!available()||authorization==null||!authorization.matches("Bearer [a-f0-9]{64}"))return null;
  UUID tenantId=tenant("pickup:"+branch);
  return dao.sessionPhones(sessionHash(authorization),tenantId,sms.configured()).stream()
    .filter(verified->verified.equals(phone)).findFirst().map(verified->dao.account(tenantId,phoneKey(tenantId,verified))).orElse(null);
 }
 private String phoneKey(UUID tenant,String phone){
  String scoped=tenant+":"+phone;
  if(lookupKey==null)return sha256(scoped); // Only enabled in the local demo profile.
  try{
   Mac mac=Mac.getInstance("HmacSHA256");
   mac.init(new SecretKeySpec(lookupKey,"HmacSHA256"));
   return HexFormat.of().formatHex(mac.doFinal(scoped.getBytes(StandardCharsets.UTF_8)));
  }catch(GeneralSecurityException e){throw new IllegalStateException(e);}
 }
 private String sessionHash(String authorization){
  if(authorization==null||!authorization.matches("Bearer [a-f0-9]{64}"))
   throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Phone verification required");
  return sha256(authorization.substring(7));
 }
 private static final class IncorrectVerificationCode extends ResponseStatusException {
  private IncorrectVerificationCode() {
   super(HttpStatus.UNAUTHORIZED,"Incorrect verification code");
  }
 }
 private static String sha256(String value){
  try{
   return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
    .digest(value.getBytes(StandardCharsets.UTF_8)));
  }catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
 }
}
