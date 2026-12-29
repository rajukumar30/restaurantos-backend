package com.restaurantos.modules.pickup;

import com.restaurantos.common.validation.InputRules;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class PickupDto {
    private PickupDto() {}

    public record Choice(@NotNull UUID itemId, @Min(1) @Max(20) int quantity) {}
    public record CheckoutRequest(@NotEmpty @Size(max = 30) List<@NotNull @Valid Choice> items,
                                  @Size(max = 120) @Pattern(regexp = InputRules.SINGLE_LINE) String guestName,
                                  @Pattern(regexp = "\\+91[6-9][0-9]{9}") String guestPhone, @Size(max = 500) String notes,
                                  @Min(1) @Max(999_999_999_999L) Long expectedAmountPaise,
                                  @Pattern(regexp = "[A-Za-z0-9_-]{3,40}") String couponCode) {
        public CheckoutRequest(List<Choice> items, String guestName, String guestPhone, String notes, Long expectedAmountPaise) {
            this(items, guestName, guestPhone, notes, expectedAmountPaise, null);
        }
        public CheckoutRequest(List<Choice> items, String guestName, String guestPhone, String notes) {
            this(items, guestName, guestPhone, notes, null);
        }
    }
    public record Contact(String name, String phone) {}
    public record Item(UUID id, String name, int quantity, long unitPricePaise, int prepMinutes, String status) {}
    public record Order(UUID id, String pickupNumber, long amountPaise, Instant paidAt, List<Item> items, String notes,
                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Contact contact,
                        String couponCode, long discountPaise, long gstPaise) {}
    /** gstPaise is tax added on top of the menu prices; it is zero when prices already include GST. */
    public record Quote(long subtotalPaise, long discountPaise, long amountPaise, String couponCode, long gstPaise) {
        public Quote(long subtotalPaise, long discountPaise, long amountPaise, String couponCode) {
            this(subtotalPaise, discountPaise, amountPaise, couponCode, 0);
        }
    }
    public record Checkout(String keyId, String gatewayOrderId, long amountPaise, boolean paid) {}
    public record PaymentReview(String paymentId, String gatewayOrderId, long amountPaise,
                                String currency, Instant observedAt) {}
    public record Settings(boolean enabled, boolean paymentsConfigured) {}
}
