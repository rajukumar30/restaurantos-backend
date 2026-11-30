package com.restaurantos.modules.dining.service;
import com.restaurantos.modules.dining.dto.DiningDto.*;
import com.restaurantos.modules.floor.dto.FloorDto.FloorAction;
import com.restaurantos.modules.floor.service.FloorService;
import com.restaurantos.modules.ordersecurity.repository.OrderSecurityDao;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
@Service
public class DiningSeatingService {
 private final FloorService floor;
 private final DiningSessionService dining;
 private final OrderSecurityDao security;
 public DiningSeatingService(FloorService floor,DiningSessionService dining,OrderSecurityDao security){this.floor=floor;this.dining=dining;this.security=security;}
 /** Only verified ordering needs automatic code issuance. All modes open a visit. */
 @Transactional
 public Seated seat(UUID tenant,UUID table,SeatRequest request,Authentication auth){
  var updated=floor.action(tenant,table,new FloorAction(request.branchId(),"SEAT",null,request.guests()),auth);
  if(updated.visitId()==null)throw new IllegalStateException("Seating did not create a visit");
  var code="SECURE".equals(security.settings(tenant,request.branchId()).mode())
   ?dining.issue(tenant,table,new CodeRequest(request.branchId(),updated.visitId()),auth):null;
  return new Seated(updated,code);
 }
}
