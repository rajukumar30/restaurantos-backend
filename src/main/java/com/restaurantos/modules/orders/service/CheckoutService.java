package com.restaurantos.modules.orders.service;
import com.restaurantos.modules.orders.dto.CheckoutDto.*;
import java.util.UUID;
import org.springframework.security.core.Authentication;
public interface CheckoutService{
 Detail guestVisit(Scope scope);
 Page page(UUID tenant,UUID branch,String filter,String search,int page,int size,Authentication auth);
 Detail detail(UUID tenant,UUID branch,UUID visit,Authentication auth);
 Detail change(UUID tenant,UUID branch,UUID visit,boolean begin,Authentication auth);
 Detail guestCheckout(Scope scope,UUID session);
 Detail guestCheckout(Scope scope,UUID session,Long revision);
 Detail selectCoupon(Scope scope,UUID session,CouponSelection selection);
 Detail guestCoupon(Scope scope,UUID session,String code);
 Detail beginWithoutCoupon(UUID tenant,UUID branch,UUID visit,Authentication auth);
 Detail beginWithCoupon(UUID tenant,UUID visit,CouponRequest request,Authentication auth);
 Detail confirmRound(UUID tenant,UUID visit,UUID order,Confirm request,Authentication auth);
 Detail finishPaidVisit(UUID tenant,UUID branch,UUID visit,Authentication auth);
 Detail confirm(UUID tenant,UUID visit,Confirm request,Authentication auth);
 Detail report(Scope scope,UUID session,Report report);
 Detail resolve(UUID tenant,UUID visit,UUID dispute,Resolve request,Authentication auth);
 Merchant merchant(UUID tenant,UUID branch,Merchant update,Authentication auth);
}
