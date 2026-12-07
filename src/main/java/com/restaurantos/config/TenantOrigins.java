package com.restaurantos.config;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Only the platform's configured DNS namespace is trusted; JWT/guest tokens still authorize requests. */
public final class TenantOrigins {
    private TenantOrigins() {}

    private static String domain(String value) {
        String domain = value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replaceFirst("\\.$", "");
        if (domain.isEmpty()) return "";
        if (domain.length() > 253 || !domain.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+")) {
            throw new IllegalArgumentException("Invalid restaurantos.tenant-base-domain");
        }
        return domain;
    }

    public static List<String> exact(String configured, String base) {
        var origins = new LinkedHashSet<String>();
        Arrays.stream(configured.split(",")).map(String::trim).filter(s -> !s.isEmpty()).forEach(origins::add);
        String domain = domain(base);
        if (!domain.isEmpty()) origins.add("https://" + domain);
        return List.copyOf(origins);
    }

    public static List<String> patterns(String base) {
        String domain = domain(base);
        return domain.isEmpty() ? List.of() : List.of("https://*." + domain);
    }
}
