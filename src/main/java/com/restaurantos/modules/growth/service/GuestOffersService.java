package com.restaurantos.modules.growth.service;
import com.restaurantos.modules.orders.repository.OrderPlacementDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.growth.repository.GuestOffersDao;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;
@Service
public class GuestOffersService{
 private final OrderPlacementDao tables;private final TenantFeatureAccess features;private final GuestOffersDao offers;
 public GuestOffersService(OrderPlacementDao tables,TenantFeatureAccess features,GuestOffersDao offers){this.tables=tables;this.features=features;this.offers=offers;}
 private UUID tenant(String qr){var ts=tables.findActiveTable(qr);if(ts.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Table unavailable");var tenant=ts.getFirst().tenantId();features.require(tenant,"GUEST_ORDERING");return tenant;}
 @Transactional(readOnly=true) public List<Map<String,Object>> list(String qr){return offers.list(tenant(qr));}
 @Transactional(readOnly=true) public Map<String,Object> check(String qr,String code){return offers.check(tenant(qr),code.toUpperCase(Locale.ROOT)).orElseThrow(()->new ResponseStatusException(HttpStatus.BAD_REQUEST,"Coupon is unavailable or expired."));}
}
