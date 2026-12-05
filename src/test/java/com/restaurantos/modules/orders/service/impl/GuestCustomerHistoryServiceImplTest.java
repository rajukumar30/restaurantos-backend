package com.restaurantos.modules.orders.service.impl;
import com.restaurantos.modules.orders.dto.GuestCustomerDto.*;
import com.restaurantos.modules.orders.repository.GuestCustomerHistoryDao;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class GuestCustomerHistoryServiceImplTest {
 private final GuestCustomerHistoryDao dao=mock(GuestCustomerHistoryDao.class);
 private final GuestSmsVerification sms=mock(GuestSmsVerification.class);
 private final MockEnvironment local=new MockEnvironment().withProperty("spring.profiles.active","local");
 @Test void demoOtpDisabledDoesNotWrite(){
  GuestCustomerHistoryServiceImpl service=new GuestCustomerHistoryServiceImpl(dao,false,local,sms,"");
  assertThrows(ResponseStatusException.class,()->service.request("qr",new PhoneRequest("+919876543210")));
  verifyNoInteractions(dao);
 }
 @Test void invalidQrDoesNotCreateChallenge(){
  GuestCustomerHistoryServiceImpl service=new GuestCustomerHistoryServiceImpl(dao,true,local,sms,"");
  assertThrows(ResponseStatusException.class,()->service.request("bad",new PhoneRequest("+919876543210")));
  verify(dao,never()).createChallenge(any(),any(),any(),any());
 }
 @Test void rejectsInvalidSessionBeforeLookup(){
  UUID tenant=UUID.randomUUID();
  when(dao.tenant("qr")).thenReturn(List.of(tenant));
  GuestCustomerHistoryServiceImpl service=new GuestCustomerHistoryServiceImpl(dao,true,local,sms,"");
  assertThrows(ResponseStatusException.class,()->service.orders("qr","Bearer invalid"));
  verify(dao,never()).orders(any(),any());
 }
 @Test void rateLimitsChallengeRequests(){
  UUID tenant=UUID.randomUUID();
  when(dao.tenant("qr")).thenReturn(List.of(tenant));
  when(dao.recentChallenges(tenant,"+919876543210")).thenReturn(3);
  GuestCustomerHistoryServiceImpl service=new GuestCustomerHistoryServiceImpl(dao,true,local,sms,"");
  assertThrows(ResponseStatusException.class,()->service.request("qr",new PhoneRequest("+919876543210")));
  verify(dao,never()).createChallenge(any(),any(),any(),any());
 }
 @Test void defaultAndReleaseProfilesRejectDemoEvenIfFlagIsEnabled(){
  for(String profiles:List.of("", "production", "local,staging", "local,prod")){
   var env=new MockEnvironment().withProperty("spring.profiles.active",profiles);
   var service=new GuestCustomerHistoryServiceImpl(dao,true,env,sms,"");
   assertEquals(503,assertThrows(ResponseStatusException.class,
    ()->service.request("qr",new PhoneRequest("+919876543210"))).getStatusCode().value());
   assertEquals(503,assertThrows(ResponseStatusException.class,
    ()->service.verify("qr",new VerifyRequest(UUID.randomUUID(),"123456"))).getStatusCode().value());
   assertEquals(503,assertThrows(ResponseStatusException.class,
    ()->service.orders("qr","Bearer "+"a".repeat(64))).getStatusCode().value());
  }
  verifyNoInteractions(dao);
 }
}
