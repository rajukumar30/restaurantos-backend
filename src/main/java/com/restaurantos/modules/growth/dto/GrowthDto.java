package com.restaurantos.modules.growth.dto;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.Instant;
import java.util.List;
public final class GrowthDto {
 private GrowthDto(){}
 public record ReplyRequest(@NotBlank @Size(max=1000) String message){}
 public record PromotionRequest(@NotBlank @Pattern(regexp="[A-Za-z0-9_-]{3,40}") String code,
  @Size(max=500) String description,@NotBlank @Pattern(regexp="PERCENT|FIXED") String discountType,
  @NotNull @DecimalMin("0.01") @Digits(integer=10,fraction=2) BigDecimal discountValue,
  @NotNull @DecimalMin("0.00") @Digits(integer=10,fraction=2) BigDecimal minimumOrderAmount,
  @NotNull OffsetDateTime startsAt,@NotNull OffsetDateTime endsAt,
  @Min(1) @Max(1000000) Integer usageLimit,@Pattern(regexp="ALL|NEW|RETURNING") String customerEligibility,
  @Min(1) @Max(10000) Integer perCustomerLimit,@DecimalMin("0.01") @Digits(integer=10,fraction=2) BigDecimal maxDiscount,
  Boolean publicOffer,@Min(1) @Max(10000) Integer minimumPriorVisits,java.util.UUID branchId,
  @Min(1) @Max(127) Integer weekdayMask,java.time.LocalTime localStart,java.time.LocalTime localEnd,@Size(max=100) String title){}
 public record CustomerGroup(String name,String maskedPhone,long orders,long visits,long paidVisits,BigDecimal orderValue,Instant lastOrderAt){}
 public record CustomerDirectory(List<CustomerGroup> items,long total,long repeatGroups,BigDecimal orderValue,int page,int size,int lookbackDays){}
 public record PromotionStatusRequest(@NotNull Boolean active){}
}
