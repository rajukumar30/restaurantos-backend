package com.restaurantos.modules.auth;

import com.restaurantos.modules.auth.dto.TenantMembership;
import com.restaurantos.modules.auth.entity.AuthUser;
import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.auth.repository.PlatformAdminAccessDao;
import com.restaurantos.modules.auth.repository.WorkspaceTransferDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkspaceIdentityServiceTest {
    private final JwtService jwt = new JwtService("synthetic-ci-only-workspace-identity-test-signing-material", 60, "test", "workspace");
    private final AuthDao auth = mock(AuthDao.class);
    private final PlatformAdminAccessDao admins = mock(PlatformAdminAccessDao.class);
    private final PlatformAdminMfa mfa = mock(PlatformAdminMfa.class);
    private final TenantFeatureAccess features = mock(TenantFeatureAccess.class);
    private final WorkspaceTransferService transfers = mock(WorkspaceTransferService.class);
    private final WorkspaceIdentityService service = new WorkspaceIdentityService(transfers, jwt, auth, admins, mfa, features, true, "orvilo.byraju.in");
    private final UUID user = UUID.randomUUID(), tenant = UUID.randomUUID(), other = UUID.randomUUID();
    private final String sourceToken = jwt.issueIdentity(user, "staff@example.test", List.of("TENANT_USER"), null);
    private final JwtService.Session source = JwtService.session(jwt.parse(sourceToken));
    private final String identity = "https://id.orvilo.byraju.in", origin = "https://mykit.orvilo.byraju.in";
    private final String proof = "a".repeat(43), code = "b".repeat(43);
    private final TenantMembership membership = new TenantMembership(tenant, "MyKit", "Owner", "mykit");

    private UsernamePasswordAuthenticationToken authentication(JwtService.Session session) {
        var a = new UsernamePasswordAuthenticationToken(user, null, List.of());
        a.setDetails(session);
        return a;
    }

    private void allowOwner() {
        when(auth.activeMembershipsWithRoles(user)).thenReturn(List.of(
                new AuthDao.MembershipWithRoles(membership, List.of("OWNER"))));
        when(auth.activeIdentity(user)).thenReturn(Optional.of(new AuthUser(user, "Staff", "staff@example.test", "unused", "ACTIVE")));
    }

    @Test void issueRequiresIdentityOriginAndCurrentMembershipForExactLabel() {
        allowOwner();
        var issued = new WorkspaceTransferService.Issued(code, Instant.now().plusSeconds(60));
        when(transfers.issue(user, source, tenant, "mykit", proof, null)).thenReturn(issued);
        var a = authentication(source);
        assertThrows(ResponseStatusException.class, () -> service.issue(a, "Bearer " + sourceToken, origin, tenant, "mykit", proof));
        assertThrows(ResponseStatusException.class, () -> service.issue(a, "Bearer " + sourceToken, identity, other, "mykit", proof));
        assertThrows(ResponseStatusException.class, () -> service.issue(a, "Bearer " + sourceToken, identity, tenant, "other", proof));
        String legacy = jwt.issue(user, "staff@example.test", List.of("TENANT_USER"));
        assertThrows(ResponseStatusException.class, () -> service.issue(authentication(JwtService.session(jwt.parse(legacy))), "Bearer " + legacy, identity, tenant, "mykit", proof));
        assertSame(issued, service.issue(a, "Bearer " + sourceToken, identity, tenant, "mykit", proof));
        verify(transfers, times(1)).issue(user, source, tenant, "mykit", proof, null);
    }

    @Test void exchangeMintsOnlySelectedMembershipAndRejectsMembershipRevocation() {
        allowOwner();
        when(transfers.redeem(code, proof, origin, tenant, "mykit")).thenReturn(
                new WorkspaceTransferDao.Grant(user, source.id(), tenant, source.expiresAt(), null));
        var result = service.exchange(code, proof, origin, tenant, "mykit");
        assertEquals(List.of(membership), result.memberships());
        assertEquals(List.of("TENANT_USER"), result.authorities());
        assertEquals(new WorkspaceScope(tenant, false, source.id()), WorkspaceScope.from(jwt.parse(result.accessToken())));
        when(auth.activeMembershipsWithRoles(user)).thenReturn(List.of());
        assertThrows(ResponseStatusException.class, () -> service.exchange(code, proof, origin, tenant, "mykit"));
        allowOwner();
        when(auth.revokedSession(source.id())).thenReturn(true);
        assertThrows(ResponseStatusException.class, () -> service.exchange(code, proof, origin, tenant, "mykit"));
    }

    @Test void mobileIdentityCanSelectOnlyItsActiveTenantAndCannotUseBrowserExchange() {
        allowOwner();
        String mobile = jwt.issueMobileIdentity(user, "staff@example.test");
        var a = authentication(JwtService.session(jwt.parse(mobile)));
        var result = service.selectMobile(a, "Bearer " + mobile, tenant, "mykit");
        assertEquals(List.of(membership), result.memberships());
        assertEquals(new WorkspaceScope(tenant, false, JwtService.session(jwt.parse(mobile)).id()),
                WorkspaceScope.from(jwt.parse(result.accessToken())));
        assertThrows(ResponseStatusException.class, () -> service.selectMobile(a, "Bearer " + mobile, other, "mykit"));
        assertThrows(ResponseStatusException.class, () -> service.selectMobile(a, "Bearer " + mobile, null, "admin"));
        assertThrows(ResponseStatusException.class, () -> service.selectMobile(authentication(source), "Bearer " + sourceToken, tenant, "mykit"));
        assertThrows(ResponseStatusException.class, () -> service.issue(a, "Bearer " + mobile, identity, tenant, "mykit", proof));
        when(auth.revokedSession(JwtService.session(jwt.parse(mobile)).id())).thenReturn(true);
        assertThrows(ResponseStatusException.class, () -> service.selectMobile(a, "Bearer " + mobile, tenant, "mykit"));
    }

    @Test void disabledFeatureAndChangedMfaCannotIssuePlatformSession() {
        var disabled = new WorkspaceIdentityService(transfers, jwt, auth, admins, mfa, features, false, "orvilo.byraju.in");
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> disabled.exchange(code, proof, origin, tenant, "mykit")).getStatusCode().value());
        verifyNoInteractions(transfers);
        allowOwner();
        String adminOrigin = "https://admin.orvilo.byraju.in";
        when(transfers.redeem(code, proof, adminOrigin, null, "admin")).thenReturn(
                new WorkspaceTransferDao.Grant(user, source.id(), null, source.expiresAt(), "old-enrollment"));
        when(admins.active(user)).thenReturn(true);
        assertThrows(ResponseStatusException.class, () -> service.exchange(code, proof, adminOrigin, null, "admin"));
        when(mfa.authorizes(user, "old-enrollment")).thenReturn(true);
        var result = service.exchange(code, proof, adminOrigin, null, "admin");
        assertTrue(result.memberships().isEmpty());
        assertEquals(List.of("PLATFORM_ADMIN"), result.authorities());
        assertTrue(WorkspaceScope.from(jwt.parse(result.accessToken())).platform());
    }
}
