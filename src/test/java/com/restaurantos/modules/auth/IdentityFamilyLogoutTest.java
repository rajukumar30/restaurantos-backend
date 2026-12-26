package com.restaurantos.modules.auth;

import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.auth.service.impl.AuthServiceImpl;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IdentityFamilyLogoutTest {
    @Test void workspaceLogoutRevokesTheSourceIdentityAndTheWorkspace() {
        var jwt = new JwtService("synthetic-ci-only-identity-family-signing-material", 60, "test", "workspace");
        var dao = mock(AuthDao.class);
        var auth = new AuthServiceImpl(dao, mock(PasswordEncoder.class), jwt,
                mock(TenantFeatureAccess.class), mock(PlatformAdminMfa.class));
        var source = new JwtService.Session(UUID.randomUUID(), Instant.now().plusSeconds(600));
        var token = jwt.issueWorkspace(UUID.randomUUID(), "test@example.test",
                new WorkspaceScope(UUID.randomUUID(), false, source.id()), source, null);
        var scoped = JwtService.session(jwt.parse(token));
        assertEquals(source.id(), scoped.sourceId());
        auth.logout(scoped);
        verify(dao).revokeSession(scoped.id(), scoped.expiresAt());
        verify(dao).revokeSession(source.id(), scoped.sourceExpiresAt());
        assertEquals(source.expiresAt().getEpochSecond(), scoped.sourceExpiresAt().getEpochSecond());
    }
}
