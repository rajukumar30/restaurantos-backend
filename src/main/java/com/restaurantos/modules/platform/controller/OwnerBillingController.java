package com.restaurantos.modules.platform.controller;

import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.platform.repository.PlatformInvoiceDao;
import com.restaurantos.modules.platform.repository.PlatformInvoiceReminderDao;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Read-only billing visibility, with server-side tenant membership enforcement. */
@RestController
@RequestMapping("/api/v1/tenants/{tenantId}/billing")
public class OwnerBillingController {
    private final AuthDao auth;
    private final PlatformInvoiceDao invoices;
    private final PlatformInvoiceReminderDao reminders;

    public OwnerBillingController(AuthDao auth, PlatformInvoiceDao invoices, PlatformInvoiceReminderDao reminders) {
        this.auth=auth;this.invoices=invoices;this.reminders=reminders;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    @GetMapping
    public Map<String,Object> overview(@PathVariable UUID tenantId, Authentication authentication) {
        if(authentication==null || !(authentication.getPrincipal() instanceof UUID userId))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Authentication required");
        boolean owner=auth.roleKeys(userId,tenantId).stream()
            .map(role->role.toUpperCase(Locale.ROOT))
            .anyMatch(role->role.equals("OWNER")||role.equals("RESTAURANT_OWNER"));
        if(!owner && !auth.isPlatformAdmin(userId))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Only restaurant owners can view billing");
        List<Map<String,Object>> rows=invoices.list(tenantId);
        LocalDate today=LocalDate.now(ZoneOffset.UTC);
        var balance=invoices.balance(tenantId,today);
        return Map.of("success",true,"data",Map.of(
            "invoices",rows,"unpaidPaise",balance.unpaid(),"overduePaise",balance.overdue(),
            "allInvoicesIncluded",true,"dueSoonCount",balance.dueSoon(),"asOf",today.toString(),
            "reminders",reminders.forTenant(tenantId)));
    }
}
