package com.restaurantos.modules.closeout;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class CloseoutDto {
    private static final String REFERENCE = "[a-zA-Z0-9_.:/-]{1,120}";
    private static final long MAX_PAISE = 99_999_999_999_999L;

    private CloseoutDto() {}

    public enum Source { TABLE, PICKUP, COUNTER }
    public enum Reason { CUSTOMER_REQUEST, ORDER_ISSUE, DUPLICATE_PAYMENT, OTHER }
    public enum Status { REQUESTED, PROCESSING, COMPLETED, FAILED }

    public record RequestRefund(@NotNull UUID id, @NotNull Source source, @NotNull UUID paymentId,
                                @Min(1) @Max(MAX_PAISE) long amountPaise, @NotNull Reason reason) {}
    public record UpdateRefund(@NotNull Status status, @Pattern(regexp = REFERENCE) String reference, Instant completedAt) {}
    public record RecordObservation(@NotNull Instant from, @NotNull Instant to,
                                    @NotNull @Min(0) @Max(MAX_PAISE) Long electronicPaise,
                                    @NotNull @Min(0) @Max(MAX_PAISE) Long cashPaise,
                                    @NotNull @Min(0) @Max(MAX_PAISE) Long electronicRefundsPaise,
                                    @NotNull @Min(0) @Max(MAX_PAISE) Long cashRefundsPaise,
                                    @NotBlank @Pattern(regexp = REFERENCE) String reference) {}

    public record Payment(Source source, UUID id, String orderReference, String paymentReference,
                          String channel, long amountPaise, Instant confirmedAt) {}
    public record Refund(UUID id, Source source, UUID paymentId, String channel, long amountPaise, Reason reason,
                         Status status, String reference, Instant requestedAt, Instant updatedAt, Instant completedAt) {}
    public record Totals(long grossPaise, long discountsPaise, long electronicPaise, long cashPaise,
                         long electronicRefundsPaise, long cashRefundsPaise,
                         long pendingRefunds, long unmatchedCaptures) {}
    public record Observation(long electronicPaise, long cashPaise, long electronicRefundsPaise,
                              long cashRefundsPaise, String reference, Instant recordedAt) {}
    public record UnconfirmedCheckout(UUID checkoutId, String gatewayOrderId, long amountPaise, Instant submittedAt) {}
    public record UnmatchedCapture(String gatewayPaymentId, String gatewayOrderId, long amountPaise,
                                   String currency, Instant observedAt, boolean possibleDuplicate) {}
    public record Report(Totals totals, Observation observation, List<Payment> payments, List<Refund> refunds,
                         boolean morePayments, boolean moreRefunds,
                         List<UnconfirmedCheckout> unconfirmedCheckouts, boolean moreUnconfirmedCheckouts,
                         List<UnmatchedCapture> unmatchedCaptures) {}
}
