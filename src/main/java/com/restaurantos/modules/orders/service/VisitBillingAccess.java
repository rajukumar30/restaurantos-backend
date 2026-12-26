package com.restaurantos.modules.orders.service;

import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.staff.repository.StaffBillingDao;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class VisitBillingAccess {
    private final TenantAccessService access;
    private final StaffBillingDao billing;
    private final TenantFeatureAccess features;

    public VisitBillingAccess(TenantAccessService access, StaffBillingDao billing, TenantFeatureAccess features) {
        this.access = access;
        this.billing = billing;
        this.features = features;
    }

    public UUID requireStaff(UUID tenant, UUID branch, Authentication authentication) {
        UUID actor = access.requirePermission(authentication, tenant, branch, "payments:read");
        access.requireBranchInTenant(tenant, branch);
        features.require(tenant, "GUEST_ORDERING");
        if (!billing.cashier(tenant, branch, actor)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cashier, manager or owner access required");
        }
        return actor;
    }

    public UUID requireCheckoutOperator(UUID tenant, UUID branch, Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof UUID actor
                && access.canRecordManualPayment(actor, tenant, branch)) {
            features.require(tenant, "GUEST_ORDERING");
            return actor;
        }
        return requireStaff(tenant, branch, authentication);
    }
}
