package com.restaurantos.modules.staff.service.impl;

import com.restaurantos.modules.platform.repository.PlatformSubscriptionDao;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.staff.dto.StaffAdminDto.*;
import com.restaurantos.modules.staff.repository.StaffAdministrationDao;
import com.restaurantos.modules.staff.service.StaffAdministrationService;
import com.restaurantos.modules.auth.PasswordRules;
import com.restaurantos.modules.auth.service.PasswordService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@Service
public class StaffAdministrationServiceImpl implements StaffAdministrationService {
    private static final Logger log = LoggerFactory.getLogger(StaffAdministrationServiceImpl.class);
    private static final List<String> ROLES = List.of("MANAGER", "KITCHEN", "CASHIER", "WAITER", "STAFF");
    private final StaffAdministrationDao dao;
    private final PasswordEncoder encoder;
    private final TenantAccessService access;
    private final PlatformSubscriptionDao subscriptions;
    private final PasswordService passwords;
    public StaffAdministrationServiceImpl(StaffAdministrationDao dao, PasswordEncoder encoder,
                                          TenantAccessService access, PlatformSubscriptionDao subscriptions,
                                          PasswordService passwords) {
        this.dao = dao; this.encoder = encoder; this.access = access; this.subscriptions = subscriptions; this.passwords = passwords;
    }

    @Override @Transactional(readOnly = true)
    public List<StaffMember> list(UUID tenantId, UUID branchId, Authentication auth) {
        access.requirePermission(auth, tenantId, branchId, "staff:read");
        boolean tenantWide = branchId == null && access.hasTenantWidePermission(auth, tenantId, "staff:read");
        return dao.list(tenantId, branchId, tenantWide);
    }
    @Override @Transactional
    public StaffCreated invite(UUID tenantId, InviteStaffRequest req, Authentication auth) {
        access.requirePermission(auth, tenantId, req.branchId(), "staff:manage");
        access.requireBranchInTenant(tenantId, req.branchId());
        String roleKey = req.roleKey().trim().toUpperCase(Locale.ROOT);
        if (!ROLES.contains(roleKey)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
            "Unsupported role. Choose MANAGER, KITCHEN, CASHIER, WAITER or STAFF.");
        if ("MANAGER".equals(roleKey) && !access.hasTenantWidePermission(auth, tenantId, "staff:manage")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only a tenant owner can assign the manager role.");
        }
        PasswordRules.require(req.temporaryPassword());
        subscriptions.lockTenant(tenantId);
        if (dao.emailExists(req.email().trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "This email already has an account. Multi-tenant staff invitations are not enabled yet.");
        }
        requireFreeSeat(tenantId);
        UUID userId = UUID.randomUUID(), tenantUserId = UUID.randomUUID(), branchUserId = UUID.randomUUID();
        UUID roleId = ensureRole(tenantId, roleKey);
        try {
            dao.createUser(userId, req.name().trim(), req.email().trim().toLowerCase(Locale.ROOT),
                req.phone(), encoder.encode(req.temporaryPassword()));
        } catch (DuplicateKeyException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This email already has an account.", duplicate);
        }
        dao.createTenantUser(tenantUserId, tenantId, userId);
        dao.createBranchUser(branchUserId, tenantId, req.branchId(), tenantUserId);
        dao.assignRole(tenantId, tenantUserId, roleId, req.branchId());
        return new StaffCreated(userId, tenantUserId, req.branchId(), roleKey, "ACTIVE");
    }
    private UUID ensureRole(UUID tenantId, String roleKey) {
        UUID found = dao.findRole(tenantId, roleKey);
        if (found != null) return found;
        UUID roleId = UUID.randomUUID();
        String displayName = switch (roleKey) {
            case "MANAGER" -> "Branch Manager";
            case "KITCHEN" -> "Kitchen Staff";
            case "CASHIER" -> "Cashier";
            case "WAITER" -> "Waiter";
            default -> "Staff";
        };
        dao.createRole(roleId, tenantId, roleKey, displayName);
        List<String> permissions = switch (roleKey) {
            case "MANAGER" -> List.of("staff:read", "staff:manage", "branch:read", "menu:read",
                "menu:manage", "orders:read", "orders:manage", "kitchen:operate", "payments:read", "reports:read","floor:read","floor:manage",
                "pickup:contact:read");
            case "KITCHEN" -> List.of("orders:read", "kitchen:operate");
            case "CASHIER" -> List.of("orders:read", "payments:read");
            case "WAITER" -> List.of("orders:read", "orders:manage","floor:read","floor:manage");
            default -> List.of("orders:read");
        };
        dao.grantPermissions(roleId, permissions);
        return roleId;
    }
    @Override @Transactional
    public StaffMember update(UUID tenantId,UUID userId,UpdateStaffRequest req,Authentication auth){
        UUID actor=access.requirePermission(auth,tenantId,req.branchId(),"staff:manage");
        if(!access.hasTenantWidePermission(auth,tenantId,"staff:manage")||userId.equals(actor))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Only restaurant owners can edit other staff accounts.");
        access.requireBranchInTenant(tenantId,req.branchId());
        String role=req.roleKey().trim().toUpperCase(Locale.ROOT);
        String status=req.accountStatus().trim().toUpperCase(Locale.ROOT);
        if(!ROLES.contains(role)||!Set.of("ACTIVE","INACTIVE").contains(status))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Select a valid staff role and account status.");
        subscriptions.lockTenant(tenantId);
        boolean eligible = "ACTIVE".equals(status) && Set.of("WAITER","STAFF").contains(role);
        Boolean requested = req.canRecordManualPayment();
        if (Boolean.TRUE.equals(requested) && (!eligible || !dao.ownsTableServiceRestaurant(tenantId,actor))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Only the owner can grant payment recording to active waiters or general staff at a table-service restaurant.");
        }
        UUID membership=dao.lockEditableMembership(tenantId,req.branchId(),userId).orElseThrow(()->
            new ResponseStatusException(HttpStatus.FORBIDDEN,"This account is protected, shared across workspaces, or not assigned to this branch."));
        if ("ACTIVE".equals(status) && !dao.isActiveMember(tenantId,membership)) {
            requireFreeSeat(tenantId);
        }
        UUID roleId=ensureRole(tenantId,role);
        dao.updateStaff(tenantId,req.branchId(),membership,userId,req.name().trim(),req.phone(),status,roleId);
        if (!eligible || requested != null) {
            dao.setManualPaymentAccess(tenantId,req.branchId(),membership,actor,eligible && Boolean.TRUE.equals(requested));
        }
        return dao.list(tenantId,req.branchId(),false).stream().filter(p->p.userId().equals(userId)).findFirst()
            .orElseThrow(()->new ResponseStatusException(HttpStatus.CONFLICT,"Staff account could not be refreshed."));
    }

    @Override @Transactional
    public void resetPassword(UUID tenantId, UUID userId, ResetStaffPassword req, Authentication auth) {
        UUID actor = access.requirePermission(auth, tenantId, req.branchId(), "staff:manage");
        if (!access.hasTenantWidePermission(auth, tenantId, "staff:manage") || userId.equals(actor))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only restaurant owners can reset other staff passwords.");
        // Excludes owners, platform administrators and accounts shared with another restaurant.
        dao.lockEditableMembership(tenantId, req.branchId(), userId).orElseThrow(() ->
            new ResponseStatusException(HttpStatus.FORBIDDEN, "This account is protected, shared across workspaces, or not assigned to this branch."));
        passwords.assign(userId, req.temporaryPassword());
        log.info("Security event action=STAFF_PASSWORD_RESET tenantId={} actorId={} userId={}", tenantId, actor, userId);
    }

    private void requireFreeSeat(UUID tenantId) {
        if (!subscriptions.hasFreeStaffSeat(tenantId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Your plan’s staff limit has been reached. Deactivate a staff account or change plans to add another.");
        }
    }
}
