package com.restaurantos.modules.auth;

import com.restaurantos.modules.auth.repository.WorkspaceTransferDao;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkspaceTransferServiceTest {
    private final WorkspaceTransferDao dao = mock(WorkspaceTransferDao.class);
    private final WorkspaceTransferService service = new WorkspaceTransferService(dao, "orvilo.byraju.in");
    private final UUID user = UUID.randomUUID(), tenant = UUID.randomUUID(), sessionId = UUID.randomUUID();
    private final String verifier = "a".repeat(43);
    private final String origin = "https://mykit.orvilo.byraju.in";

    @Test void storesOnlyDigestAndBoundsLifetimeToSourceSession() {
        Instant expiry = Instant.now().plusSeconds(30);
        var issued = service.issue(user, new JwtService.Session(sessionId, expiry), tenant, "mykit",
                WorkspaceTransferService.challenge(verifier));
        assertEquals(43, issued.code().length());
        assertEquals(expiry, issued.expiresAt());
        assertFalse(issued.toString().contains(issued.code()));
        verify(dao).insert(eq(WorkspaceTransferService.hashCode(issued.code())), eq(user), eq(sessionId),
                eq(tenant), eq(origin), eq(WorkspaceTransferService.challenge(verifier)), eq(expiry));
    }

    @Test void redemptionRequiresExactOriginAndCorrectVerifier() {
        String code = "b".repeat(43);
        when(dao.consume(WorkspaceTransferService.hashCode(code), origin,
                WorkspaceTransferService.challenge(verifier)))
            .thenReturn(Optional.of(new WorkspaceTransferDao.Grant(user, sessionId, tenant)))
            .thenReturn(Optional.empty());
        assertThrows(ResponseStatusException.class, () -> service.redeem(code, verifier,
                origin + ".evil.com", tenant, "mykit"));
        assertThrows(ResponseStatusException.class, () -> service.redeem(code, "c".repeat(43), origin, tenant, "mykit"));
        assertEquals(user, service.redeem(code, verifier, origin, tenant, "mykit").userId());
        assertThrows(ResponseStatusException.class, () -> service.redeem(code, verifier, origin, tenant, "mykit"));
    }

    @Test void refusesReservedOrMalformedTenantDestinations() {
        var source = new JwtService.Session(sessionId, Instant.now().plusSeconds(300));
        for (String label : new String[]{"id", "admin", "a.b", "bad-", "https://evil.com"}) {
            assertThrows(ResponseStatusException.class, () -> service.issue(user, source, tenant, label,
                    WorkspaceTransferService.challenge(verifier)));
        }
        assertThrows(ResponseStatusException.class, () -> service.issue(user, source, null, "mykit",
                WorkspaceTransferService.challenge(verifier)));
        verifyNoInteractions(dao);
    }

    @Test void refusesExpiredSourceAndCapsLongSourceAtOneMinute() {
        assertThrows(ResponseStatusException.class, () -> service.issue(user,
                new JwtService.Session(sessionId, Instant.now().minusSeconds(1)), tenant, "mykit",
                WorkspaceTransferService.challenge(verifier)));
        Instant before = Instant.now();
        var issued = service.issue(user, new JwtService.Session(sessionId, before.plusSeconds(3600)),
                tenant, "mykit", WorkspaceTransferService.challenge(verifier));
        assertFalse(issued.expiresAt().isBefore(before.plusSeconds(60)));
        assertFalse(issued.expiresAt().isAfter(Instant.now().plusSeconds(60)));
    }
}
