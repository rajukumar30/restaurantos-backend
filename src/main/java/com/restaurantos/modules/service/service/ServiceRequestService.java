package com.restaurantos.modules.service.service;
import com.restaurantos.modules.service.dto.ServiceRequestDto.*;
import com.restaurantos.modules.orders.dto.CheckoutDto.Scope;
import org.springframework.security.core.Authentication;
import java.util.*;
public interface ServiceRequestService {
 boolean availability(String qrToken);
 ServiceRequest create(Scope visit,CreateRequest request);
 List<ServiceRequest> guestList(Scope visit);
 ServiceRequest cancel(Scope visit,UUID requestId);
 List<ServiceRequest> staffList(UUID tenantId,UUID branchId,Authentication auth);
 ServiceRequest update(UUID tenantId,UUID requestId,UUID branchId,UpdateRequest request,Authentication auth);
}
