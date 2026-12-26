package com.restaurantos.modules.service.service.impl;
import com.restaurantos.modules.service.dto.ServiceRequestDto.*;
import com.restaurantos.modules.orders.dto.CheckoutDto.Scope;
import com.restaurantos.modules.service.repository.ServiceRequestDao;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.realtime.service.RealtimeEventPublisher;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class ServiceRequestServiceImplTest {
 private final ServiceRequestDao dao=mock(ServiceRequestDao.class);
 private final TenantAccessService access=mock(TenantAccessService.class);
 private final TenantFeatureAccess features=mock(TenantFeatureAccess.class);
 private final ServiceRequestServiceImpl service=new ServiceRequestServiceImpl(dao,access,features,mock(RealtimeEventPublisher.class));
 @Test void deniesGuestServiceRequestBeforeAnyWriteWhenFeatureIsDisabled(){
  UUID table=UUID.randomUUID(),tenant=UUID.randomUUID(),branch=UUID.randomUUID();
  var visit = new Scope(tenant,branch,table,UUID.randomUUID());
  doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN))
   .when(features).require(tenant,"SERVICE_REQUESTS");
  assertThrows(ResponseStatusException.class,()->service.create(visit,new CreateRequest("WATER",null)));
  verify(dao,never()).insert(any(),any(),any());
 }
 @Test void deniesStaffServiceRequestsBeforeReadingTenantData(){
  UUID tenant=UUID.randomUUID(),branch=UUID.randomUUID();
  org.springframework.security.core.Authentication auth=mock(org.springframework.security.core.Authentication.class);
  when(dao.tableService(tenant)).thenReturn(true);
  doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN))
   .when(features).require(tenant,"SERVICE_REQUESTS");
  assertThrows(ResponseStatusException.class,()->service.staffList(tenant,branch,auth));
  verify(access).requirePermission(auth,tenant,branch,"orders:read");
  verify(dao,never()).staffList(any(),any());
 }
 @Test void rejectsInvalidQr(){
  assertThrows(ResponseStatusException.class,()->service.availability("bad"));
  verify(dao,never()).insert(any(),any(),any());
 }
 @Test void rejectsUnsupportedRequestType(){
  UUID table=UUID.randomUUID(),tenant=UUID.randomUUID(),branch=UUID.randomUUID();
  var visit = new Scope(tenant,branch,table,UUID.randomUUID());
  assertThrows(ResponseStatusException.class,()->service.create(visit,new CreateRequest("UNKNOWN",null)));
 }
 @Test void rejectsOtherWithoutNotes(){
  UUID table=UUID.randomUUID(),tenant=UUID.randomUUID(),branch=UUID.randomUUID();
  var visit = new Scope(tenant,branch,table,UUID.randomUUID());
  assertThrows(ResponseStatusException.class,()->service.create(visit,new CreateRequest("OTHER",null)));
 }
}
