package com.restaurantos.modules.orders.service;
import com.restaurantos.modules.orders.dto.GuestCustomerDto.*;
import java.util.List;
import java.util.UUID;
public interface GuestCustomerHistoryService {
 boolean available();
 void revoke(String qrToken,String authorization);
 UUID accountForPickup(UUID branch,String phone,String authorization);
 OtpRequested request(String qrToken,PhoneRequest body);
 VerifiedSession verify(String qrToken,VerifyRequest body);
 List<CustomerOrder> orders(String qrToken,String authorization);
}
