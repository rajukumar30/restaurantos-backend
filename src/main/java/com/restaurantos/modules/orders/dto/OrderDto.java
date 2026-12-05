package com.restaurantos.modules.orders.dto;
import com.restaurantos.common.validation.InputRules;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import java.math.BigDecimal;
public final class OrderDto {
 private OrderDto(){}
    public record PlaceOrderRequest(@NotEmpty @Size(max=50) List<@NotNull @Valid OrderLineRequest> items,
                                    @NotBlank @Size(min = 2, max = 120) @Pattern(regexp=InputRules.SINGLE_LINE,message="Control characters are not allowed") String customerName,
                                    @NotBlank @Pattern(regexp = "\\+91[6-9][0-9]{9}") String customerPhone,
                                    @Size(max = 500) String notes,
                                    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) @Pattern(regexp="[A-Z0-9_-]{3,40}") String couponCode,
                                    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) @Positive @Digits(integer=10,fraction=2) BigDecimal expectedTotal) {
        public PlaceOrderRequest(List<OrderLineRequest> items,String customerName,String customerPhone,String notes,String couponCode){
            this(items,customerName,customerPhone,notes,couponCode,null);
        }
        public PlaceOrderRequest(List<OrderLineRequest> items,String customerName,String customerPhone,String notes){
            this(items,customerName,customerPhone,notes,null);
        }
    }
    public record OrderLineRequest(@NotNull UUID menuItemId, @Min(1) @Max(20) int quantity) {}
    public record UpdateOrderStatusRequest(@NotNull UUID branchId, @NotNull @Size(max = 20) String status) {}
    public record OrderReceipt(UUID orderId, String orderNumber, String tableName,
                               BigDecimal totalAmount, String status) {}
    public record PublicOrderStatus(String orderNumber, String status, BigDecimal totalAmount, java.time.Instant createdAt) {}
    public record OrderSummary(UUID id, String orderNumber, String tableName, String status,
                               BigDecimal totalAmount, int lineCount, int itemCount, String itemsSummary,
                               java.time.Instant createdAt, String notes) {
        public OrderSummary(UUID id, String orderNumber, String tableName, String status, BigDecimal totalAmount,
                            int lineCount, int itemCount, String itemsSummary, java.time.Instant createdAt) {
            this(id,orderNumber,tableName,status,totalAmount,lineCount,itemCount,itemsSummary,createdAt,null);
        }
    }
    public record OrderStatusUpdated(UUID orderId, String status) {}

 public record OrderWorkspaceQuery(UUID branchId,java.time.LocalDate date,String mode,String status,String search,int page,int size){}
 public record OrderWorkspacePage(java.time.LocalDate date,java.time.LocalDate today,String timezone,String mode,
  Map<String,Long> counts,long activeQueue,long olderActive,List<OrderSummary> items,long total,int page,int size){}
}
