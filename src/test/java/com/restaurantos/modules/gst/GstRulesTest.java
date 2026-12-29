package com.restaurantos.modules.gst;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class GstRulesTest {
    @Test void addsEqualHalvesOnTopOfThePrice() {
        assertEquals(new GstAmounts(10_000, 250, 250), GstAmounts.added(10_000, new BigDecimal("5")));
        // 2.5% of Rs 99.99 is 249.975 paise
        assertEquals(new GstAmounts(9_999, 250, 250), GstAmounts.added(9_999, new BigDecimal("5.00")));
        assertEquals(new GstAmounts(10_000, 900, 900), GstAmounts.added(10_000, new BigDecimal("18")));
    }

    @Test void takesTaxOutOfAnInclusivePriceWithoutChangingTheTotal() {
        assertEquals(new GstAmounts(10_000, 250, 250), GstAmounts.included(10_500, new BigDecimal("5")));
        for (long total = 1; total < 5_000; total++) {
            var split = GstAmounts.included(total, new BigDecimal("5"));
            assertEquals(total, split.total());
            assertEquals(split.cgst(), split.sgst());
        }
    }

    @Test void checksGstinFormatStateAndCheckDigit() {
        // The worked example published with the GSTIN check digit rules.
        assertTrue(Gstin.valid("27AAPFU0939F1ZV"));
        assertFalse(Gstin.valid("27AAPFU0939F1ZW"));
        assertFalse(Gstin.valid("27AAPFU0993F1ZV"));
        String unknownState = "99AAPFU0939F1Z";
        assertFalse(Gstin.valid(unknownState + Gstin.checkDigit(unknownState)));
        assertFalse(Gstin.valid(null));
        assertEquals("Maharashtra", Gstin.state("27AAPFU0939F1ZV"));
        assertEquals("SGST", Gstin.localTax("27AAPFU0939F1ZV"));
        assertEquals("UTGST", Gstin.localTax("04AAPFU0939F1ZV"));
    }

    @Test void financialYearChangesAtMidnightInIndia() {
        assertEquals("2526", GstDao.financialYear(Instant.parse("2026-03-31T18:29:59Z")));
        assertEquals("2627", GstDao.financialYear(Instant.parse("2026-03-31T18:30:00Z")));
        assertEquals("9900", GstDao.financialYear(Instant.parse("2099-06-01T00:00:00Z")));
    }
}
