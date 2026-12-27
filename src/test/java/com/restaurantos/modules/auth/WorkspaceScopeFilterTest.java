package com.restaurantos.modules.auth;

import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.auth.repository.PlatformAdminAccessDao;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkspaceScopeFilterTest {
    @Test void restrictsScopedTokensEvenIfUserHasAnotherMembership() throws Exception {
        var jwt = new JwtService("synthetic-ci-only-workspace-scope-test-signing-material", 60, "test", "workspace");
        var dao = mock(AuthDao.class);
        var filter = new JwtAuthenticationFilter(jwt, mock(PlatformAdminAccessDao.class), dao,
                mock(TenantFeatureAccess.class), mock(PlatformAdminMfa.class));
        UUID user = UUID.randomUUID(), tenant = UUID.randomUUID(), other = UUID.randomUUID();
        var source = new JwtService.Session(UUID.randomUUID(), Instant.now().plusSeconds(120));
        var token = jwt.issueWorkspace(user, "staff@example.test",
                new WorkspaceScope(tenant, false, source.id()), source, null);
        when(dao.activeUser(user)).thenReturn(true);
        when(dao.activeWorkspaceMembership(user, tenant)).thenReturn(true);
        when(dao.activeWorkspaceMembership(user, other)).thenReturn(true);
        when(dao.roleKeys(user, tenant)).thenReturn(List.of("OWNER"));
        String identity = jwt.issueIdentity(user, "staff@example.test", List.of("TENANT_USER"), null);
        assertEquals(403, request(filter, identity, "/api/v1/tenants/" + tenant + "/orders"));
        assertEquals(403, request(filter, identity, "/api/v1/platform/audit"));
        assertEquals(200, request(filter, identity, "/api/v1/auth/workspace/issue"));
        assertEquals(200, request(filter, token, "/api/v1/tenants/" + tenant + "/orders"));
        assertEquals(403, request(filter, token, "/api/v1/tenants/" + other + "/orders"));
        assertEquals(403, request(filter, token, "/api/v1/platform/audit"));
        assertEquals(200, request(filter, token, "/api/v1/auth/password/change"));
        assertEquals(403, request(filter, identity, "/api/v1/auth/password/change"));
        when(dao.passwordReplacedSince(eq(user), any())).thenReturn(true);
        assertEquals(401, request(filter, token, "/api/v1/tenants/" + tenant + "/orders"));
        assertEquals(401, request(filter, identity, "/api/v1/auth/workspace/issue"));
        when(dao.passwordReplacedSince(eq(user), any())).thenReturn(false);
        when(dao.activeWorkspaceMembership(user, tenant)).thenReturn(false);
        assertEquals(403, request(filter, token, "/api/v1/tenants/" + tenant + "/orders"));
        when(dao.revokedSession(source.id())).thenReturn(true);
        assertEquals(401, request(filter, token, "/api/v1/tenants/" + tenant + "/orders"));
    }

    private int request(JwtAuthenticationFilter filter, String token, String path) throws Exception {
        var req = new MockHttpServletRequest("GET", path);
        req.addHeader("Authorization", "Bearer " + token);
        var res = new MockHttpServletResponse();
        try {
            filter.doFilter(req, res, (r, s) -> {
                assertNotNull(SecurityContextHolder.getContext().getAuthentication());
            });
            return res.getStatus();
        } finally { SecurityContextHolder.clearContext(); }
    }
}
