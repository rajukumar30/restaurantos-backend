package com.restaurantos.modules.growth.service.impl;
import com.restaurantos.modules.growth.repository.GrowthDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class CustomerDirectoryTest{
 @Test void verifiesOwnerAndEntitlementBeforeDirectoryRead(){
  var dao=mock(GrowthDao.class);var features=mock(TenantFeatureAccess.class);var service=new GrowthServiceImpl(dao,features);
  UUID tenant=UUID.randomUUID(),actor=UUID.randomUUID();var auth=new UsernamePasswordAuthenticationToken(actor,null);
  assertThrows(ResponseStatusException.class,()->service.customers(tenant,0,"",auth));verify(dao,never()).customers(any(),anyInt(),anyString());verifyNoInteractions(features);
  when(dao.owner(tenant,actor)).thenReturn(true);
  assertThrows(ResponseStatusException.class,()->service.customers(tenant,-1,"",auth));
  service.customers(tenant,0,"O'Neil",auth);verify(features,atLeastOnce()).require(tenant,"OWNER_ANALYTICS");verify(dao).customers(tenant,0,"O'Neil");
 }
}
