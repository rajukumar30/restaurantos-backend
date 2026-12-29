package com.restaurantos.modules.gst;

import java.util.Map;
import java.util.Set;

/** Checks the format, state code and check digit of a GST registration number. It cannot tell if the number is active. */
public final class Gstin {
    private static final String DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    // These union territories charge UTGST; Delhi, Puducherry and Jammu & Kashmir charge SGST.
    private static final Set<String> UNION_TERRITORY_TAX = Set.of("04", "26", "31", "35", "38");
    private static final Map<String, String> STATES = Map.ofEntries(
            Map.entry("01", "Jammu and Kashmir"), Map.entry("02", "Himachal Pradesh"), Map.entry("03", "Punjab"),
            Map.entry("04", "Chandigarh"), Map.entry("05", "Uttarakhand"), Map.entry("06", "Haryana"),
            Map.entry("07", "Delhi"), Map.entry("08", "Rajasthan"), Map.entry("09", "Uttar Pradesh"),
            Map.entry("10", "Bihar"), Map.entry("11", "Sikkim"), Map.entry("12", "Arunachal Pradesh"),
            Map.entry("13", "Nagaland"), Map.entry("14", "Manipur"), Map.entry("15", "Mizoram"),
            Map.entry("16", "Tripura"), Map.entry("17", "Meghalaya"), Map.entry("18", "Assam"),
            Map.entry("19", "West Bengal"), Map.entry("20", "Jharkhand"), Map.entry("21", "Odisha"),
            Map.entry("22", "Chhattisgarh"), Map.entry("23", "Madhya Pradesh"), Map.entry("24", "Gujarat"),
            Map.entry("26", "Dadra and Nagar Haveli and Daman and Diu"), Map.entry("27", "Maharashtra"),
            Map.entry("29", "Karnataka"), Map.entry("30", "Goa"), Map.entry("31", "Lakshadweep"),
            Map.entry("32", "Kerala"), Map.entry("33", "Tamil Nadu"), Map.entry("34", "Puducherry"),
            Map.entry("35", "Andaman and Nicobar Islands"), Map.entry("36", "Telangana"),
            Map.entry("37", "Andhra Pradesh"), Map.entry("38", "Ladakh"));

    private Gstin() {}

    public static boolean valid(String value) {
        return value != null && value.matches("[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]")
                && STATES.containsKey(value.substring(0, 2))
                && checkDigit(value.substring(0, 14)) == value.charAt(14);
    }

    static char checkDigit(String first14) {
        int sum = 0;
        for (int i = 0; i < 14; i++) {
            int product = DIGITS.indexOf(first14.charAt(i)) * (i % 2 + 1);
            sum += product / 36 + product % 36;
        }
        return DIGITS.charAt((36 - sum % 36) % 36);
    }

    public static String state(String gstin) { return STATES.get(gstin.substring(0, 2)); }
    public static String localTax(String gstin) {
        return UNION_TERRITORY_TAX.contains(gstin.substring(0, 2)) ? "UTGST" : "SGST";
    }
}
