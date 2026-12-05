package com.restaurantos.modules.subscription.service.impl;
import com.restaurantos.modules.subscription.dto.PlanRequest;
import com.restaurantos.modules.subscription.entity.SubscriptionPlan;
import com.restaurantos.modules.subscription.repository.SubscriptionPlanDao;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import java.time.OffsetDateTime;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class PlanServiceImplTest {
 private final SubscriptionPlanDao dao=mock(SubscriptionPlanDao.class);
 private final PlanServiceImpl service=new PlanServiceImpl(dao);
 @Test void rejectsNegativePriceBeforeDatabaseWrite(){
  assertThrows(ResponseStatusException.class,()->service.create(new PlanRequest("Free","", -1L,0L,null,null)));
  verifyNoInteractions(dao);
 }
 @Test void createsFreeDraftPlan(){
  UUID id=UUID.randomUUID();
  SubscriptionPlan plan=new SubscriptionPlan(id,"Free","Starter",0,0,"DRAFT",OffsetDateTime.now(),2,1);
  when(dao.insert("Free","Starter",0,0,2,1)).thenReturn(id);
  when(dao.findById(id)).thenReturn(plan);
  assertEquals("DRAFT",service.create(new PlanRequest(" Free ","Starter",0L,0L,2,1)).status());
 }
 @Test void rejectsInvalidCapacityBeforeDatabaseWrite(){
  assertThrows(ResponseStatusException.class,()->service.create(new PlanRequest("Free","",0L,0L,-1,1)));
  assertThrows(ResponseStatusException.class,()->service.create(new PlanRequest("Free","",0L,0L,0,0)));
  verifyNoInteractions(dao);
 }
 @Test void planRevisionCopiesCapacity(){
  UUID source=UUID.randomUUID(), copy=UUID.randomUUID();
  SubscriptionPlan plan=new SubscriptionPlan(source,"Starter","",0,0,"ACTIVE",OffsetDateTime.now(),0,1);
  when(dao.lockById(source)).thenReturn(plan);
  when(dao.insert(startsWith("Starter"),eq(""),eq(0L),eq(0L),eq(0),eq(1))).thenReturn(copy);
  when(dao.findById(copy)).thenReturn(plan);
  service.createVersion(source);
  verify(dao).copyFeatures(source,copy);
 }
 @Test void refusesEditingNonDraftPlan(){
  UUID id=UUID.randomUUID();
  when(dao.updateDraft(id,"Basic","",100L,1000L,null,null)).thenReturn(0);
  assertThrows(ResponseStatusException.class,()->service.update(id,new PlanRequest("Basic","",100L,1000L,null,null)));
 }
 @Test void cannotActivateAlreadyActivePlan(){
  UUID id=UUID.randomUUID();
  when(dao.changeStatus(id,"DRAFT","ACTIVE")).thenReturn(0);
  assertThrows(ResponseStatusException.class,()->service.activate(id));
 }
}
