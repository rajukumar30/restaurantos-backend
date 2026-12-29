package com.restaurantos.modules.gst;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class GstDto {
    private GstDto() {}
    /** Service accounting code for restaurant food service. */
    public static final String SAC = "996331";

    public enum Scheme { REGULAR, COMPOSITION }

    public record Profile(UUID id, Scheme scheme, String gstin, String legalName, String address, BigDecimal rate,
                          boolean pricesIncludeTax, String invoicePrefix) {
        public boolean taxAdded() { return scheme == Scheme.REGULAR && !pricesIncludeTax; }
        public GstAmounts split(long total, long added) {
            if (scheme == Scheme.COMPOSITION) return new GstAmounts(total, 0, 0);
            return pricesIncludeTax ? GstAmounts.included(total, rate)
                    : new GstAmounts(total - added, added / 2, added / 2);
        }
    }

    private static final String PRINTABLE = "[\\x20-\\x7E]*";
    public record Update(boolean enabled, Scheme scheme, @Size(max = 15) String gstin,
                         @Size(max = 150) @Pattern(regexp = PRINTABLE, message = "must use English letters") String legalName,
                         @Size(max = 300) @Pattern(regexp = PRINTABLE, message = "must use English letters") String address,
                         BigDecimal rate, boolean pricesIncludeTax, @Size(max = 4) String invoicePrefix) {}
    /** The saved details stay visible after GST is switched off. */
    public record Settings(boolean enabled, Profile profile) {}

    /** GST shown on a bill. Before checkout, applied is false and the amounts are an estimate. */
    public record BillGst(Scheme scheme, BigDecimal rate, boolean pricesIncludeTax, String localTax, BigDecimal taxable,
                          BigDecimal cgst, BigDecimal sgst, BigDecimal payable, boolean applied,
                          String gstin, String invoiceNumber) {
        public static BillGst of(Profile profile, GstAmounts amounts, boolean applied, String number) {
            return new BillGst(profile.scheme(), profile.rate(), profile.pricesIncludeTax(), Gstin.localTax(profile.gstin()),
                    GstAmounts.rupees(amounts.taxable()), GstAmounts.rupees(amounts.cgst()),
                    GstAmounts.rupees(amounts.sgst()), GstAmounts.rupees(amounts.total()), applied, profile.gstin(), number);
        }
    }

    public record Invoice(String number, Instant issuedAt, Profile profile, GstAmounts amounts) {}

    public record RegisterRow(String invoiceNumber, Instant issuedAt, String gstin, Scheme scheme, BigDecimal rate,
                              String reference, long taxablePaise, long cgstPaise, long sgstPaise, long totalPaise,
                              long refundedPaise) {}
    public record Register(List<RegisterRow> invoices, long taxablePaise, long cgstPaise, long sgstPaise,
                           long totalPaise, long refundedPaise) {}
}
