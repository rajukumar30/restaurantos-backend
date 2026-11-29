package com.restaurantos.modules.onboarding.service.impl;
import com.restaurantos.modules.onboarding.dto.EarlyAccessDto.*;
import com.restaurantos.modules.onboarding.repository.EarlyAccessDao;
import com.restaurantos.modules.platform.service.RestaurantOnboardingService;
import com.restaurantos.modules.platform.service.PlatformSubscriptionService;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class EarlyAccessServiceImplTest{
 private final EarlyAccessDao dao=mock(EarlyAccessDao.class);
 private final RestaurantOnboardingService restaurants=mock(RestaurantOnboardingService.class);
 private final PlatformSubscriptionService subscriptions=mock(PlatformSubscriptionService.class);
 private final EarlyAccessServiceImpl service=new EarlyAccessServiceImpl(dao,restaurants,subscriptions);
 private final UUID planId=UUID.randomUUID();
 private Apply request(){return new Apply("Cafe","Owner","Owner@example.com","9999999999","Delhi","CAFE",1,planId,"ANNUAL");}
 @Test void applicationStoresSelectedPriceWithoutProvisioning(){
  when(dao.settings(true)).thenReturn(new Settings(true,5));when(dao.activePlan(planId)).thenReturn(Optional.of(new Plan(planId,"Basic","",9900,99900)));
  service.apply(request());verify(dao).insert(request(),"owner@example.com",99900L);verifyNoInteractions(restaurants,subscriptions);
 }
 @Test void closedWaitlistAndInactivePlanAreRejected(){
  when(dao.settings(true)).thenReturn(new Settings(false,5));assertThrows(ResponseStatusException.class,()->service.apply(request()));
  when(dao.settings(true)).thenReturn(new Settings(true,5));assertThrows(ResponseStatusException.class,()->service.apply(request()));verifyNoInteractions(restaurants,subscriptions);
 }
 @Test void duplicateDoesNotProvision(){
  when(dao.settings(true)).thenReturn(new Settings(true,5));when(dao.emailExists("owner@example.com")).thenReturn(true);service.apply(request());verify(dao,never()).insert(any(),any(),anyLong());verifyNoInteractions(restaurants,subscriptions);
 }
 @Test void invalidInvitationPreviewDoesNotProvision(){
  assertThrows(ResponseStatusException.class,()->service.details(new InvitationProof("a".repeat(64))));verifyNoInteractions(restaurants,subscriptions);
 }
 @Test void paidPlanCannotBeInvitedWithoutComplimentaryTrial(){
  UUID id=UUID.randomUUID(),actor=UUID.randomUUID();
  var app=new Application(id,"Cafe","Owner","owner@example.com","9999999999","Delhi","CAFE",1,planId,"Basic","MONTHLY",9900L,"PENDING",java.time.Instant.now(),null,null);
  when(dao.settings(true)).thenReturn(new Settings(true,5));when(dao.lock(id)).thenReturn(Optional.of(app));when(dao.activePlan(planId)).thenReturn(Optional.of(new Plan(planId,"Basic","",9900,99900)));
  var auth=new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(actor,null,List.of());
  assertThrows(ResponseStatusException.class,()->service.invite(id,new Invite(null),auth));verify(dao,never()).invite(any(),any(),any(),any(),any());
  when(dao.usedSlots(id)).thenReturn(5);assertThrows(ResponseStatusException.class,()->service.invite(id,new Invite(14),auth));verify(dao,never()).invite(any(),any(),any(),any(),any());
 }
 @Test void invalidInvitationDoesNotProvision(){
  when(dao.settings(true)).thenReturn(new Settings(true,5));assertThrows(ResponseStatusException.class,()->service.register(new Redeem("a".repeat(64),"strong-password","Main",true)));verifyNoInteractions(restaurants,subscriptions);
 }
}
