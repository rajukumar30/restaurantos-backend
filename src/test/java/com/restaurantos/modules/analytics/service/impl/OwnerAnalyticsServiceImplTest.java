package com.restaurantos.modules.analytics.service.impl;
import com.restaurantos.modules.analytics.repository.OwnerAnalyticsDao;
import com.restaurantos.modules.growth.repository.GrowthDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.staff.TenantAccessService;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class OwnerAnalyticsServiceImplTest{
 private final OwnerAnalyticsDao dao=mock(OwnerAnalyticsDao.class);
 private final GrowthDao owners=mock(GrowthDao.class);
 private final TenantAccessService access=mock(TenantAccessService.class);
 private final TenantFeatureAccess features=mock(TenantFeatureAccess.class);
 private final OwnerAnalyticsServiceImpl service=new OwnerAnalyticsServiceImpl(dao,access,owners,features);
 private final UUID tenant=UUID.randomUUID(),branch=UUID.randomUUID(),user=UUID.randomUUID();
 private final varAuth auth=new varAuth(user);
 private static class varAuth extends UsernamePasswordAuthenticationToken{varAuth(UUID user){super(user,null,List.of());}}
 @Test void deniesOtherTenant(){assertThrows(ResponseStatusException.class,()->service.report(tenant,branch,7,null,null,auth));verifyNoInteractions(dao,access,features);}
 @Test void dateRangeUsesBranchTimezoneAndIsBounded(){
  when(owners.owner(tenant,user)).thenReturn(true);when(dao.timezone(tenant,branch)).thenReturn("Asia/Kolkata");
  var today=LocalDate.now(ZoneId.of("Asia/Kolkata"));service.report(tenant,branch,365,null,null,auth);
  verify(dao).report(tenant,branch,today.minusDays(364),today,ZoneId.of("Asia/Kolkata"));
  verify(access).requireBranchInTenant(tenant,branch);verify(features).require(tenant,"OWNER_ANALYTICS");
  assertThrows(ResponseStatusException.class,()->service.report(tenant,branch,367,null,null,auth));
  assertThrows(ResponseStatusException.class,()->service.report(tenant,branch,null,today,today.plusDays(1),auth));
 }
}
