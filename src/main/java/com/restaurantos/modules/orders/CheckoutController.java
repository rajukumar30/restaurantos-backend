package com.restaurantos.modules.orders;
import com.restaurantos.modules.dining.service.DiningSessionService;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.orders.dto.CheckoutDto.*;
import com.restaurantos.modules.orders.service.CheckoutService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import java.util.UUID;
@RestController
public class CheckoutController{
 private final CheckoutService service;private final DiningSessionService dining;public CheckoutController(CheckoutService service,DiningSessionService dining){this.service=service;this.dining=dining;}
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
 @GetMapping("/api/v1/public/qr/{qr}/orders/{order}/bill")
 public ResponseEntity<ApiResponse<Detail>> guest(@PathVariable String qr,@PathVariable UUID order,@RequestHeader(value="X-Dining-Session",required=false) String session){var v=dining.require(qr,session,false,false);dining.requireOrder(v,order);return privateBill("Bill loaded",service.guestVisit(v.scope()));}
 @Transactional
 @PostMapping("/api/v1/public/qr/{qr}/orders/{order}/bill/checkout")
 public ApiResponse<Detail> beginGuest(@PathVariable String qr,@PathVariable UUID order,@RequestHeader(value="X-Dining-Session",required=false) String session){var v=dining.require(qr,session,true,false);dining.requireOrder(v,order);return ApiResponse.success("Checkout requested",service.guestCheckout(v.scope(),v.sessionId()));}
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
 @GetMapping("/api/v1/public/qr/{qr}/visit/bill")
 public ResponseEntity<ApiResponse<Detail>> current(@PathVariable String qr,@RequestHeader(value="X-Dining-Session",required=false) String session){return privateBill("Current visit bill",service.guestVisit(dining.require(qr,session,false,false).scope()));}
 @Transactional
 @PostMapping("/api/v1/public/qr/{qr}/visit/bill/checkout")
 public ApiResponse<Detail> currentCheckout(@PathVariable String qr,@RequestParam(required=false) Long couponRevision,@RequestHeader(value="X-Dining-Session",required=false) String session){var v=dining.require(qr,session,true,false);return ApiResponse.success("Checkout requested",service.guestCheckout(v.scope(),v.sessionId(),couponRevision));}
 @Transactional
 @PostMapping("/api/v1/public/qr/{qr}/visit/bill/disputes")
 public ApiResponse<Detail> report(@PathVariable String qr,@RequestHeader(value="X-Dining-Session",required=false) String session,@Valid @RequestBody Report r){var v=dining.require(qr,session,true,false);return ApiResponse.success("Order flagged for review",service.report(v.scope(),v.sessionId(),r));}
 @PostMapping("/api/v1/tenants/{tenant}/checkout/{visit}/disputes/{dispute}/resolve")
 public ApiResponse<Detail> resolve(@PathVariable UUID tenant,@PathVariable UUID visit,@PathVariable UUID dispute,@Valid @RequestBody Resolve r,Authentication auth){return ApiResponse.success("Order dispute resolved",service.resolve(tenant,visit,dispute,r,auth));}
 @GetMapping("/api/v1/tenants/{tenant}/checkout")
 public ApiResponse<Page> page(@PathVariable UUID tenant,@RequestParam UUID branchId,@RequestParam(defaultValue="pending") String filter,@RequestParam(defaultValue="") String search,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size,Authentication auth){return ApiResponse.success("Bills loaded",service.page(tenant,branchId,filter,search,page,size,auth));}
 @GetMapping("/api/v1/tenants/{tenant}/checkout/{visit}")
 public ResponseEntity<ApiResponse<Detail>> detail(@PathVariable UUID tenant,@PathVariable UUID visit,@RequestParam UUID branchId,Authentication auth){return privateBill("Bill loaded",service.detail(tenant,branchId,visit,auth));}
 @PostMapping("/api/v1/tenants/{tenant}/checkout/{visit}/begin")
 public ApiResponse<Detail> begin(@PathVariable UUID tenant,@PathVariable UUID visit,@Valid @RequestBody VisitAction r,Authentication auth){return ApiResponse.success("Checkout started",service.change(tenant,r.branchId(),visit,true,auth));}
 @PostMapping("/api/v1/tenants/{tenant}/checkout/{visit}/begin-with-coupon")
 public ApiResponse<Detail> coupon(@PathVariable UUID tenant,@PathVariable UUID visit,@Valid @RequestBody CouponRequest r,Authentication auth){return ApiResponse.success("Discount applied and checkout started",service.beginWithCoupon(tenant,visit,r,auth));}
 @Transactional
 @PutMapping("/api/v1/public/qr/{qr}/visit/bill/coupon-selection")
 public ApiResponse<Detail> selectCoupon(@PathVariable String qr,@RequestHeader("X-Dining-Session") String session,@Valid @RequestBody CouponSelection selection){
  var visit=dining.require(qr,session,true,true);
  return ApiResponse.success("Table coupon selection updated",service.selectCoupon(visit.scope(),visit.sessionId(),selection));
 }
 @Transactional
 @PostMapping("/api/v1/public/qr/{qr}/visit/bill/checkout-coupon")
 public ApiResponse<Detail> guestCoupon(@PathVariable String qr,@RequestHeader(value="X-Dining-Session",required=false) String session,@Valid @RequestBody GuestCouponRequest r){var v=dining.require(qr,session,true,false);return ApiResponse.success("Discount applied",service.guestCoupon(v.scope(),v.sessionId(),r.code()));}
 @PostMapping("/api/v1/tenants/{tenant}/checkout/{visit}/begin-without-coupon")
 public ApiResponse<Detail> noCoupon(@PathVariable UUID tenant,@PathVariable UUID visit,@Valid @RequestBody VisitAction r,Authentication auth){return ApiResponse.success("Checkout started without coupon",service.beginWithoutCoupon(tenant,r.branchId(),visit,auth));}
 @PostMapping("/api/v1/tenants/{tenant}/checkout/{visit}/resume")
 public ApiResponse<Detail> resume(@PathVariable UUID tenant,@PathVariable UUID visit,@Valid @RequestBody VisitAction r,Authentication auth){return ApiResponse.success("Ordering resumed",service.change(tenant,r.branchId(),visit,false,auth));}
 @PostMapping("/api/v1/tenants/{tenant}/checkout/{visit}/confirm")
 public ApiResponse<Detail> confirm(@PathVariable UUID tenant,@PathVariable UUID visit,@Valid @RequestBody Confirm r,Authentication auth){return ApiResponse.success("Payment recorded",service.confirm(tenant,visit,r,auth));}
 @PostMapping("/api/v1/tenants/{tenant}/checkout/{visit}/rounds/{order}/confirm")
 public ApiResponse<Detail> confirmRound(@PathVariable UUID tenant,@PathVariable UUID visit,@PathVariable UUID order,
  @Valid @RequestBody Confirm r,Authentication auth){
  return ApiResponse.success("Order payment recorded",service.confirmRound(tenant,visit,order,r,auth));
 }
 @PostMapping("/api/v1/tenants/{tenant}/checkout/{visit}/finish-paid-visit")
 public ApiResponse<Detail> finishPaidVisit(@PathVariable UUID tenant,@PathVariable UUID visit,
  @Valid @RequestBody VisitAction r,Authentication auth){
  return ApiResponse.success("Paid visit finished",service.finishPaidVisit(tenant,r.branchId(),visit,auth));
 }
 @GetMapping("/api/v1/tenants/{tenant}/checkout-settings")
 public ApiResponse<Merchant> settings(@PathVariable UUID tenant,@RequestParam UUID branchId,Authentication auth){return ApiResponse.success("Merchant loaded",service.merchant(tenant,branchId,null,auth));}
 @PutMapping("/api/v1/tenants/{tenant}/checkout-settings")
 public ApiResponse<Merchant> update(@PathVariable UUID tenant,@RequestParam UUID branchId,@Valid @RequestBody Merchant r,Authentication auth){return ApiResponse.success("Merchant updated",service.merchant(tenant,branchId,r,auth));}
 private ResponseEntity<ApiResponse<Detail>> privateBill(String message, Detail bill) {
  return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(message,bill));
 }
}
