package com.restaurantos.modules.gst;

import com.restaurantos.modules.gst.GstDto.*;
import com.restaurantos.modules.staff.TenantAccessService;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class GstService {
    static final int REGISTER_LIMIT = 20_000;
    private static final List<BigDecimal> RATES = List.of(new BigDecimal("5"), new BigDecimal("18"));
    private final GstDao dao;
    private final TenantAccessService access;

    public GstService(GstDao dao, TenantAccessService access) { this.dao = dao; this.access = access; }

    @Transactional(readOnly = true)
    public Settings settings(UUID tenant, UUID branch, Authentication auth) {
        requireOwner(tenant, branch, auth);
        return current(tenant, branch);
    }

    private Settings current(UUID tenant, UUID branch) {
        return new Settings(dao.active(tenant, branch).isPresent(), dao.latest(tenant, branch).orElse(null));
    }

    @Transactional
    public Settings update(UUID tenant, UUID branch, Update request, Authentication auth) {
        UUID actor = requireOwner(tenant, branch, auth);
        // Reject bad details before anything is switched off.
        Profile profile = request.enabled() ? validated(request) : null;
        dao.lockBranch(tenant, branch);
        dao.deactivate(tenant, branch);
        if (profile != null) dao.insert(tenant, branch, actor, profile);
        return current(tenant, branch);
    }

    @Transactional(readOnly = true)
    public Register register(UUID tenant, UUID branch, YearMonth month, Authentication auth) {
        requireOwner(tenant, branch, auth);
        var rows = dao.register(tenant, branch, month.atDay(1).atStartOfDay(GstDao.INDIA).toInstant(),
                month.plusMonths(1).atDay(1).atStartOfDay(GstDao.INDIA).toInstant(), REGISTER_LIMIT + 1);
        // A report used for tax filing must never be cut short silently.
        if (rows.size() > REGISTER_LIMIT) throw bad("This month has too many invoices to show here. Contact support for an export.");
        return new Register(rows, rows.stream().mapToLong(RegisterRow::taxablePaise).sum(),
                rows.stream().mapToLong(RegisterRow::cgstPaise).sum(), rows.stream().mapToLong(RegisterRow::sgstPaise).sum(),
                rows.stream().mapToLong(RegisterRow::totalPaise).sum(), rows.stream().mapToLong(RegisterRow::refundedPaise).sum());
    }

    private static Profile validated(Update r) {
        if (r.scheme() == null) throw bad("Choose a GST scheme.");
        String gstin = trim(r.gstin()).toUpperCase(Locale.ROOT), name = trim(r.legalName()), address = trim(r.address()),
                prefix = trim(r.invoicePrefix()).toUpperCase(Locale.ROOT);
        if (!Gstin.valid(gstin)) throw bad("This GSTIN is not valid. Check all 15 characters.");
        if (name.isEmpty() || address.isEmpty()) throw bad("Enter the legal name and address from the GST certificate.");
        if (!prefix.matches("[A-Z0-9]{1,4}")) throw bad("Use 1 to 4 letters or numbers for the invoice prefix.");
        boolean composition = r.scheme() == Scheme.COMPOSITION;
        if (!composition && (r.rate() == null || RATES.stream().noneMatch(rate -> rate.compareTo(r.rate()) == 0))) {
            throw bad("Choose a GST rate of 5% or 18%.");
        }
        return new Profile(UUID.randomUUID(), r.scheme(), gstin, name, address, composition ? BigDecimal.ZERO : r.rate(),
                composition || r.pricesIncludeTax(), prefix);
    }

    private UUID requireOwner(UUID tenant, UUID branch, Authentication auth) {
        UUID actor = access.requirePermission(auth, tenant, branch, "payments:read");
        access.requireBranchInTenant(tenant, branch);
        if (!access.hasTenantWidePermission(auth, tenant, "staff:manage")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Owner access required");
        }
        return actor;
    }

    private static String trim(String value) { return value == null ? "" : value.trim(); }
    private static ResponseStatusException bad(String reason) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason); }
}
