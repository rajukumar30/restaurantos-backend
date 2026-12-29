package com.restaurantos.modules.orders.dto;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
public final class CheckoutDto {
 private CheckoutDto(){}
 public record Merchant(@Size(max=150) String upiId,@Size(max=100) String merchantName,Boolean payBeforePreparation){
  public Merchant(String upiId,String merchantName){this(upiId,merchantName,null);}
 }
 public record Bill(UUID visitId,UUID tableId,String tableName,String billNumber,String status,Instant openedAt,
 BigDecimal total,BigDecimal paid,BigDecimal due,int orderCount,int unfinished,String upiId,String merchantName,Instant requestedAt,int disputes,long couponRevision,String selectedCoupon){
 public Bill(UUID visitId,UUID tableId,String tableName,String billNumber,String status,Instant openedAt,BigDecimal total,BigDecimal paid,BigDecimal due,int orderCount,int unfinished,String upiId,String merchantName,Instant requestedAt,int disputes){this(visitId,tableId,tableName,billNumber,status,openedAt,total,paid,due,orderCount,unfinished,upiId,merchantName,requestedAt,disputes,0,null);}
 public Bill(UUID visitId,UUID tableId,String tableName,String billNumber,String status,Instant openedAt,BigDecimal total,BigDecimal paid,BigDecimal due,int orderCount,int unfinished,String upiId,String merchantName,Instant requestedAt){this(visitId,tableId,tableName,billNumber,status,openedAt,total,paid,due,orderCount,unfinished,upiId,merchantName,requestedAt,0);}
 }
 public record Line(String orderNumber,String itemName,int quantity,BigDecimal lineTotal){}
 public record Discount(String code,BigDecimal subtotal,BigDecimal amount){}
 public record PendingRound(UUID orderId,String orderNumber,BigDecimal amount){}
 public record Detail(Bill bill,List<Line> items,List<Dispute> disputes,Discount discount,List<String> requestedCoupons,List<PendingRound> pendingRounds,com.restaurantos.modules.gst.GstDto.BillGst gst){
 public Detail(Bill bill,List<Line> items,List<Dispute> disputes,Discount discount,List<String> requestedCoupons,List<PendingRound> pendingRounds){this(bill,items,disputes,discount,requestedCoupons,pendingRounds,null);}
 public Detail(Bill bill,List<Line> items,List<Dispute> disputes,Discount discount,List<String> requestedCoupons){this(bill,items,disputes,discount,requestedCoupons,List.of());}public Detail(Bill bill,List<Line> items,List<Dispute> disputes,Discount discount){this(bill,items,disputes,discount,List.of());}public Detail(Bill bill,List<Line> items,List<Dispute> disputes){this(bill,items,disputes,null,List.of());}public Detail(Bill bill,List<Line> items){this(bill,items,List.of(),null,List.of());}}
 public record CouponRequest(@NotNull UUID branchId,@NotBlank @Pattern(regexp="[A-Za-z0-9_-]{3,40}") String code){}
 public record Coupon(UUID id,String code,String type,BigDecimal value,BigDecimal minimum,String eligibility,Integer perCustomerLimit,BigDecimal maxDiscount,int minimumPriorVisits){public Coupon(UUID id,String code,String type,BigDecimal value,BigDecimal minimum){this(id,code,type,value,minimum,"ALL",null,null,1);}}
 public record GuestCouponRequest(@NotBlank @Pattern(regexp="[A-Za-z0-9_-]{3,40}") String code){}
 public record CouponSelection(@NotNull @PositiveOrZero Long revision,@Pattern(regexp="[A-Z0-9_-]{3,40}") String code){}
 public record CustomerHistory(long paidVisits,boolean newOfferReserved){}
 public record GrossOrder(UUID orderId,BigDecimal amount){}
 public record Dispute(UUID id,String orderNumber,String orderStatus,String status,String reason,String resolution,Instant createdAt){}
 public record Report(@NotBlank @Size(max=40) String orderNumber,@NotBlank @Size(max=250) String reason){}
 public record Resolve(@NotNull UUID branchId,@NotBlank @Size(max=10) String action,@NotBlank @Size(max=250) String reason){}
 public record Page(List<Bill> bills,long total,int page,int size){}
 public record VisitAction(@NotNull UUID branchId){}
 public record Confirm(@NotNull UUID branchId,@NotNull UUID paymentKey,@NotNull @DecimalMin("0.01") @Digits(integer=10,fraction=2) BigDecimal amount,
 @NotBlank @Size(max=20) String method,@Size(max=120) String reference){}
 public record Allocation(UUID orderId,BigDecimal due){}
 public record Scope(UUID tenant,UUID branch,UUID table,UUID visit){}
}
