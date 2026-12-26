package com.restaurantos.modules.platform;

import java.util.Set;

/** System DNS labels must never be allocated to restaurant tenants. */
public final class ReservedRestaurantDomains {
    private ReservedRestaurantDomains() {}
    private static final Set<String> RESERVED = Set.of("www", "admin", "api", "app", "support", "login", "mail", "status", "docs", "id", "auth", "assets", "cdn");
    public static boolean contains(String label) {
        return label != null && RESERVED.contains(label);
    }
}
