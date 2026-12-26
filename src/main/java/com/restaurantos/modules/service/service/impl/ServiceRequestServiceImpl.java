package com.restaurantos.modules.service.service.impl;
import com.restaurantos.modules.service.dto.ServiceRequestDto.*;
import com.restaurantos.modules.orders.dto.CheckoutDto.Scope;
import com.restaurantos.modules.service.repository.ServiceRequestDao;
import com.restaurantos.modules.service.service.ServiceRequestService;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.realtime.dto.RealtimeEvent;
import com.restaurantos.modules.realtime.service.RealtimeEventPublisher;
import com.restaurantos.modules.staff.TenantAccessService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
@Service
public class ServiceRequestServiceImpl implements ServiceRequestService {
 private final ServiceRequestDao dao;
 private final TenantAccessService access;
 private final TenantFeatureAccess features;
 private final RealtimeEventPublisher events;
 public ServiceRequestServiceImpl(ServiceRequestDao dao,TenantAccessService access,TenantFeatureAccess features,RealtimeEventPublisher events){
  this.dao=dao;this.access=access;this.features=features;this.events=events;
 }
 private TableInfo table(String qrToken){
  List<TableInfo> tables=dao.tables(qrToken);
  if(tables.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Invalid table QR code");
  return tables.getFirst();
 }
 @Transactional(readOnly=true)
 public boolean availability(String qrToken){
  return features.enabled(table(qrToken).tenantId(),"SERVICE_REQUESTS");
 }
 @Transactional
 public ServiceRequest create(Scope visit,CreateRequest request){
  features.require(visit.tenant(),"SERVICE_REQUESTS");
  if(!List.of("WAITER","CLEANING","WATER","CUTLERY","BILL","OTHER").contains(request.type()))
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unsupported service request");
  if("OTHER".equals(request.type())&&(request.notes()==null||request.notes().isBlank()))
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Please describe what you need");
  List<ServiceRequest> active=dao.active(visit,request.type());
  if(!active.isEmpty())return active.getFirst();
  UUID id=UUID.randomUUID();
  dao.insert(id,visit,request);
  events.publishServiceRequestAfterCommit(serviceEvent("SERVICE_REQUEST_CREATED",visit.tenant(),visit.branch(),id,visit.table()));
  return new ServiceRequest(id,request.type(),"REQUESTED",request.notes(),Instant.now(),null);
 }
 @Transactional(readOnly=true)
 public List<ServiceRequest> guestList(Scope visit){
  features.require(visit.tenant(),"SERVICE_REQUESTS");
  return dao.guestList(visit);
 }
 @Transactional
 public ServiceRequest cancel(Scope visit,UUID requestId){
  features.require(visit.tenant(),"SERVICE_REQUESTS");
  if(dao.cancel(requestId,visit)==0)
   throw new ResponseStatusException(HttpStatus.CONFLICT,"Request cannot be cancelled");
  ServiceRequest result=getOne(requestId,visit.tenant(),visit.branch());
  events.publishServiceRequestAfterCommit(serviceEvent("SERVICE_REQUEST_CANCELLED",visit.tenant(),visit.branch(),requestId,visit.table()));
  return result;
 }
 @Transactional(readOnly=true)
 public List<ServiceRequest> staffList(UUID tenantId,UUID branchId,Authentication auth){
  access.requirePermission(auth,tenantId,branchId,"orders:read");
  access.requireBranchInTenant(tenantId,branchId);
  requireTableService(tenantId);
  features.require(tenantId,"SERVICE_REQUESTS");
  return dao.staffList(tenantId,branchId);
 }
 @Transactional
 public ServiceRequest update(UUID tenantId,UUID requestId,UUID branchId,UpdateRequest request,Authentication auth){
  UUID staff=access.requirePermission(auth,tenantId,branchId,"orders:manage");
  access.requireBranchInTenant(tenantId,branchId);
  requireTableService(tenantId);
  features.require(tenantId,"SERVICE_REQUESTS");
  if(!List.of("ON_THE_WAY","COMPLETED").contains(request.status()))
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid status transition");
  int changed=dao.update(requestId,tenantId,branchId,request.status(),staff);
  if(changed==0){
   return dao.find(requestId,tenantId,branchId).stream()
    .filter(current->request.status().equals(current.status())).findFirst()
    .orElseThrow(()->new ResponseStatusException(HttpStatus.CONFLICT,"Request status has changed"));
  }
  ServiceRequest result=getOne(requestId,tenantId,branchId);
  events.publishServiceRequestAfterCommit(serviceEvent("SERVICE_REQUEST_UPDATED",tenantId,branchId,requestId,dao.requestTable(requestId,tenantId,branchId).getFirst()));
  return result;
 }
 private void requireTableService(UUID tenantId){
  if(!dao.tableService(tenantId))
   throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Table assistance is unavailable for this restaurant.");
 }
 private RealtimeEvent serviceEvent(String type,UUID tenantId,UUID branchId,UUID requestId,UUID tableId){
  return new RealtimeEvent(UUID.randomUUID(),type,tenantId,branchId,requestId,1,Instant.now(),
   Map.of("tableId",tableId.toString()));
 }
 private ServiceRequest getOne(UUID id,UUID tenantId,UUID branchId){
  List<ServiceRequest> rows=dao.find(id,tenantId,branchId);
  if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Request not found");
  return rows.getFirst();
 }
}
