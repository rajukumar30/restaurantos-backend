package com.restaurantos.modules.orders.service.impl;
import com.restaurantos.modules.orders.dto.OrderDto.*;
import com.restaurantos.modules.orders.repository.OrderQueryDao;
import com.restaurantos.modules.orders.service.OrderQueryService;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.realtime.dto.RealtimeEvent;
import com.restaurantos.modules.realtime.service.RealtimeEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.time.*;
@Service
public class OrderQueryServiceImpl implements OrderQueryService {
 private final OrderQueryDao dao;
 private final TenantAccessService access;
 private final TenantFeatureAccess featureAccess;
 private final RealtimeEventPublisher events;
 public OrderQueryServiceImpl(OrderQueryDao dao,TenantAccessService access,TenantFeatureAccess featureAccess,RealtimeEventPublisher events){this.dao=dao;this.access=access;this.featureAccess=featureAccess;this.events=events;}
 @Transactional(readOnly=true)
 public PublicOrderStatus publicStatus(String qrToken,UUID orderId){
  List<PublicOrderStatus> results=dao.publicStatus(qrToken,orderId);
  if(results.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Order not found for this table.");
  return results.getFirst();
 }
 @Transactional(readOnly=true)
 public List<OrderSummary> list(UUID tenantId,UUID branchId,Authentication auth){
  access.requirePermission(auth,tenantId,branchId,"orders:read");
  access.requireBranchInTenant(tenantId,branchId);
  featureAccess.require(tenantId,"GUEST_ORDERING");
  return dao.list(tenantId,branchId);
 }
 @Transactional(readOnly=true)
 public List<OrderSummary> listLive(UUID tenantId,UUID branchId,Authentication auth){
  access.requirePermission(auth,tenantId,branchId,"orders:read");
  access.requireBranchInTenant(tenantId,branchId);
  featureAccess.require(tenantId,"GUEST_ORDERING");
  return dao.listLive(tenantId,branchId);
 }
 @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
 public OrderWorkspacePage workspace(UUID tenantId,OrderWorkspaceQuery q,Authentication auth){
  access.requirePermission(auth,tenantId,q.branchId(),"orders:read");
  access.requireBranchInTenant(tenantId,q.branchId());featureAccess.require(tenantId,"GUEST_ORDERING");
  if(!Set.of("day","live","history").contains(q.mode())||!Set.of("ALL","NEW","ACCEPTED","PREPARING","READY","SERVED","CANCELLED").contains(q.status())||q.search().length()>120||q.page()<1||q.page()>100000||q.size()<1||q.size()>50)
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid order filters.");
  ZoneId zone;
  try{zone=ZoneId.of(dao.branchTimezone(tenantId,q.branchId()));}catch(java.time.DateTimeException e){throw new ResponseStatusException(HttpStatus.CONFLICT,"Branch timezone is invalid. Contact your administrator.");}
  LocalDate today=LocalDate.now(zone),date="live".equals(q.mode())?today:"history".equals(q.mode())?q.date():q.date()==null?today:q.date();
  if(date!=null&&(date.isAfter(today)||date.getYear()<2000))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Select a valid past or current date.");
  return dao.workspace(tenantId,q,date,today,zone);
 }
 @Transactional(readOnly=true)
 public OrderSummary get(UUID tenantId,UUID branchId,UUID orderId,Authentication auth){
  access.requirePermission(auth,tenantId,branchId,"orders:read");
  access.requireBranchInTenant(tenantId,branchId);
  featureAccess.require(tenantId,"GUEST_ORDERING");
  var result=dao.findById(tenantId,branchId,orderId);
  if(result.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Order not found in this branch.");
  return result.getFirst();
 }
 @Transactional
 public OrderStatusUpdated updateStatus(UUID tenantId,UUID orderId,UpdateOrderStatusRequest request,Authentication auth){
  access.requirePermission(auth,tenantId,request.branchId(),"orders:manage");
  access.requireBranchInTenant(tenantId,request.branchId());
  featureAccess.require(tenantId,"GUEST_ORDERING");
  String status=request.status().trim().toUpperCase(Locale.ROOT);
  if(!List.of("ACCEPTED","PREPARING","READY","SERVED","CANCELLED").contains(status))
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unsupported order status.");
  var updatedTable=dao.updateStatusReturningTable(tenantId,request.branchId(),orderId,status);
  if(updatedTable.isEmpty()){
   if("SERVED".equals(status)&&dao.isServed(tenantId,request.branchId(),orderId))return new OrderStatusUpdated(orderId,status);
   throw new ResponseStatusException(HttpStatus.CONFLICT,"Order status changed or this transition is not allowed.");
  }
  UUID table=updatedTable.get();
  if("SERVED".equals(status)){
   UUID actorId=(UUID)auth.getPrincipal();
   dao.recordServed(tenantId,request.branchId(),orderId,actorId);
  }
  events.publishAfterCommit(new RealtimeEvent(UUID.randomUUID(),"ORDER_STATUS_CHANGED",tenantId,request.branchId(),orderId,1,Instant.now(),table==null?Map.of():Map.of("tableId",table.toString())));
  return new OrderStatusUpdated(orderId,status);
 }
}
