package com.restaurantos.modules.auth;

import com.restaurantos.modules.auth.dto.LoginResponse;
import com.restaurantos.modules.auth.dto.TenantMembership;
import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.auth.repository.PlatformAdminAccessDao;
import com.restaurantos.modules.platform.ReservedRestaurantDomains;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class WorkspaceIdentityService {
    private final WorkspaceTransferService transfers;
    private final JwtService jwt;
    private final AuthDao auth;
    private final PlatformAdminAccessDao admins;
    private final PlatformAdminMfa mfa;
    private final TenantFeatureAccess features;
    private final boolean enabled;
    private final String identityOrigin;

    public WorkspaceIdentityService(WorkspaceTransferService transfers, JwtService jwt, AuthDao auth,
            PlatformAdminAccessDao admins, PlatformAdminMfa mfa, TenantFeatureAccess features,
            @Value("${restaurantos.identity.enabled:false}") boolean enabled,
            @Value("${restaurantos.tenant-base-domain:orvilo.byraju.in}") String domain) {
        this.transfers = transfers;
        this.jwt = jwt;
        this.auth = auth;
        this.admins = admins;
        this.mfa = mfa;
        this.features = features;
        this.enabled = enabled;
        this.identityOrigin = "https://id." + domain.trim().toLowerCase(Locale.ROOT).replaceFirst("\\.$", "");
    }

    public void requireIdentityOrigin(String origin) {
        requireEnabled();
        if (!identityOrigin.equals(origin)) throw denied();
    }

    public WorkspaceTransferService.Issued issue(Authentication authentication, String authorization,
                                                 String origin, UUID tenantId, String label, String challenge) {
        requireEnabled();
        if (!identityOrigin.equals(origin) || authentication == null ||
                !(authentication.getPrincipal() instanceof UUID userId) ||
                !(authentication.getDetails() instanceof JwtService.Session authenticatedSession) ||
                authorization == null || !authorization.startsWith("Bearer ")) throw denied();
        var claims = jwt.parse(authorization.substring(7));
        var source = JwtService.session(claims);
        if (!userId.toString().equals(claims.getSubject()) || !source.id().equals(authenticatedSession.id()) ||
                !JwtService.identityOnly(claims) || JwtService.mobileIdentity(claims) || WorkspaceScope.from(claims) != null || auth.revokedSession(source.id())) throw denied();
        String enrollment = null;
        if (tenantId == null) {
            List<?> roles = claims.get("authorities", List.class);
            enrollment = claims.get("platformMfa", String.class);
            if (!"admin".equals(label) || roles == null || !roles.contains("PLATFORM_ADMIN") ||
                    !admins.active(userId) || !mfa.authorizes(userId, enrollment)) throw denied();
        } else {
            requireMembership(userId, tenantId, label);
        }
        return transfers.issue(userId, source, tenantId, label, challenge, enrollment);
    }

    public LoginResponse exchange(String code, String verifier, String origin, UUID tenantId, String label) {
        requireEnabled();
        var grant = transfers.redeem(code, verifier, origin, tenantId, label);
        if (grant.sourceExpiresAt() == null || !grant.sourceExpiresAt().isAfter(Instant.now()) ||
                auth.revokedSession(grant.sourceSessionId())) throw denied();
        var user = auth.activeIdentity(grant.userId()).orElseThrow(WorkspaceIdentityService::denied);
        List<TenantMembership> memberships;
        List<String> authorities;
        if (tenantId == null) {
            if (!"admin".equals(label) || !admins.active(user.id()) || !mfa.authorizes(user.id(), grant.sourceMfa()))
                throw denied();
            memberships = List.of();
            authorities = List.of("PLATFORM_ADMIN");
        } else {
            memberships = List.of(requireMembership(user.id(), tenantId, label));
            authorities = List.of("TENANT_USER");
        }
        var source = new JwtService.Session(grant.sourceSessionId(), grant.sourceExpiresAt());
        var scope = new WorkspaceScope(tenantId, tenantId == null, source.id());
        String token = jwt.issueWorkspace(user.id(), user.email(), scope, source, grant.sourceMfa());
        return new LoginResponse(token, "Bearer", user.id(), user.name(), user.email(), authorities, memberships);
    }

    /** Native clients authenticate directly against the same identity service; no browser Origin is fabricated. */
    public LoginResponse selectMobile(Authentication authentication, String authorization, UUID tenantId, String label) {
        requireEnabled();
        if (tenantId == null || authentication == null || !(authentication.getPrincipal() instanceof UUID userId) ||
                !(authentication.getDetails() instanceof JwtService.Session authenticatedSession) ||
                authorization == null || !authorization.startsWith("Bearer ")) throw denied();
        var claims = jwt.parse(authorization.substring(7));
        var source = JwtService.session(claims);
        if (!userId.toString().equals(claims.getSubject()) || !source.id().equals(authenticatedSession.id()) ||
                !JwtService.identityOnly(claims) || !JwtService.mobileIdentity(claims) ||
                WorkspaceScope.from(claims) != null || auth.revokedSession(source.id())) throw denied();
        var membership = requireMembership(userId, tenantId, label);
        var user = auth.activeIdentity(userId).orElseThrow(WorkspaceIdentityService::denied);
        var scope = new WorkspaceScope(tenantId, false, source.id());
        return new LoginResponse(jwt.issueWorkspace(user.id(), user.email(), scope, source, null),
                "Bearer", user.id(), user.name(), user.email(), List.of("TENANT_USER"), List.of(membership));
    }

    private TenantMembership requireMembership(UUID userId, UUID tenantId, String label) {
        if (label == null || ReservedRestaurantDomains.contains(label)) throw denied();
        return auth.activeMembershipsWithRoles(userId).stream()
            .filter(m -> tenantId.equals(m.membership().tenantId()) && label.equals(m.membership().subdomain()))
            .filter(m -> allowedRoles(tenantId, m.roleKeys()))
            .map(AuthDao.MembershipWithRoles::membership).findFirst().orElseThrow(WorkspaceIdentityService::denied);
    }

    private boolean allowedRoles(UUID tenantId, List<String> roleKeys) {
        List<String> roles = roleKeys.stream().map(r -> r.toUpperCase(Locale.ROOT)).toList();
        if (roles.isEmpty()) return false;
        if (roles.stream().anyMatch(r -> !List.of("KITCHEN", "KITCHEN_STAFF", "WAITER", "WAITER_STAFF").contains(r))) return true;
        return (roles.stream().anyMatch(r -> r.equals("KITCHEN") || r.equals("KITCHEN_STAFF"))
                    && features.enabled(tenantId, "KITCHEN_DISPLAY")) ||
                (roles.stream().anyMatch(r -> r.equals("WAITER") || r.equals("WAITER_STAFF"))
                    && features.enabled(tenantId, "WAITER_DASHBOARD"));
    }

    private void requireEnabled() {
        if (!enabled) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workspace identity unavailable");
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Workspace access denied");
    }
}
