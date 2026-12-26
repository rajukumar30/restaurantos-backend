package com.restaurantos.modules.growth.service;
import com.restaurantos.modules.orders.repository.OrderPlacementDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.growth.repository.GuestOffersDao;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;
import java.math.BigDecimal;
import com.restaurantos.modules.orders.dto.OrderDto.OrderLineRequest;
@Service
public class GuestOffersService{
 private final OrderPlacementDao tables;private final TenantFeatureAccess features;private final GuestOffersDao offers;
 public GuestOffersService(OrderPlacementDao tables,TenantFeatureAccess features,GuestOffersDao offers){this.tables=tables;this.features=features;this.offers=offers;}
 private com.restaurantos.modules.orders.entity.QrTable table(String qr){var ts=tables.findActiveTable(qr);if(ts.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Table unavailable");var tenant=ts.getFirst().tenantId();features.require(tenant,"GUEST_ORDERING");return ts.getFirst();}
 @Transactional(readOnly=true) public List<Map<String,Object>> list(String qr){var table=table(qr);return offers.list(table.tenantId(),table.branchId());}
 @Transactional(readOnly=true) public Map<String,Object> check(String qr,String code,List<OrderLineRequest> items){
  var table=table(qr);var offer=offers.check(table.tenantId(),table.branchId(),code.toUpperCase(Locale.ROOT)).orElseThrow(()->new ResponseStatusException(HttpStatus.BAD_REQUEST,"Coupon is unavailable or expired."));
  if(items==null)return offer;
  Map<UUID,Integer> quantities=new HashMap<>();
  for(var item:items)if(quantities.putIfAbsent(item.menuItemId(),item.quantity())!=null)
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Duplicate cart item.");
  var lines=tables.findAvailableItems(table.tenantId(),table.branchId(),quantities);
  if(lines.size()!=items.size())throw new ResponseStatusException(HttpStatus.CONFLICT,"Menu availability changed. Refresh your cart.");
  var subtotal=lines.stream().map(line->line.unitPrice().multiply(BigDecimal.valueOf(line.quantity()))).reduce(BigDecimal.ZERO,BigDecimal::add);
  var amount=PromotionAmounts.discount((String)offer.get("discountType"),(BigDecimal)offer.get("discountValue"),(BigDecimal)offer.get("maxDiscount"),subtotal);
  var result=new HashMap<>(offer);
  result.put("quotedSubtotal",subtotal);
  result.put("estimatedDiscount",subtotal.compareTo((BigDecimal)offer.get("minimumOrderAmount"))>=0 && amount.compareTo(subtotal)<0 ? amount:BigDecimal.ZERO);
  return result;
 }
}
