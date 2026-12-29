package com.restaurantos.modules.gst;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** GST arithmetic in paise. Central and state tax are always equal, so the two halves add up exactly. */
public record GstAmounts(long taxable, long cgst, long sgst) {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    public long tax() { return cgst + sgst; }
    public long total() { return taxable + tax(); }

    /** The menu price excludes GST: tax is added on top. */
    public static GstAmounts added(long taxable, BigDecimal rate) {
        long half = half(taxable, rate, HUNDRED);
        return new GstAmounts(taxable, half, half);
    }

    /** The menu price already includes GST: tax is taken out of the total. */
    public static GstAmounts included(long total, BigDecimal rate) {
        long half = half(total, rate, HUNDRED.add(rate));
        return new GstAmounts(total - 2 * half, half, half);
    }

    private static long half(long amount, BigDecimal rate, BigDecimal base) {
        return BigDecimal.valueOf(amount).multiply(rate)
                .divide(base.multiply(BigDecimal.TWO), 0, RoundingMode.HALF_UP).longValueExact();
    }

    public static long paise(BigDecimal rupees) { return rupees.movePointRight(2).longValueExact(); }
    public static BigDecimal rupees(long paise) { return BigDecimal.valueOf(paise, 2); }
}
