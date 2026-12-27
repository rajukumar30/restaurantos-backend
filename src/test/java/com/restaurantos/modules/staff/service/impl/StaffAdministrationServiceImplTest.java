package com.restaurantos.modules.staff.service.impl;

import com.restaurantos.modules.platform.repository.PlatformSubscriptionDao;
import com.restaurantos.modules.staff.TenantAccessService;
import com.restaurantos.modules.staff.dto.StaffAdminDto.*;
import com.restaurantos.modules.staff.repository.StaffAdministrationDao;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StaffAdministrationServiceImplTest {
    private final StaffAdministrationDao dao = mock(StaffAdministrationDao.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final TenantAccessService access = mock(TenantAccessService.class);
    private final PlatformSubscriptionDao subscriptions = mock(PlatformSubscriptionDao.class);
    private final com.restaurantos.modules.auth.service.PasswordService passwords = mock(com.restaurantos.modules.auth.service.PasswordService.class);
    private final StaffAdministrationServiceImpl service = new StaffAdministrationServiceImpl(dao,encoder,access,subscriptions,passwords);
    private final UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID();
    private final UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(UUID.randomUUID(),null);
    private InviteStaffRequest req(String role) {
        return new InviteStaffRequest("Test Staff", "Test@EXAMPLE.com", null, "temporary-password", branch, role);
    }
    @Test void rejectsUnsupportedRoles() {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
            () -> service.invite(tenant, req("OWNER"), auth)).getStatusCode());
        verify(dao, never()).createUser(any(),any(),any(),any(),any());
    }
    @Test void onlyTenantWideManagerCanAssignManager() {
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
            () -> service.invite(tenant, req("MANAGER"), auth)).getStatusCode());
        verify(dao, never()).createUser(any(),any(),any(),any(),any());
    }
    @Test void createsWaiterWithBranchScopeAndLowercaseEmail() {
        when(subscriptions.hasFreeStaffSeat(tenant)).thenReturn(true);
        when(encoder.encode(anyString())).thenReturn("hash");
        var created = service.invite(tenant,req("waiter"),auth);
        assertEquals("WAITER",created.roleKey());
        verify(dao).createUser(eq(created.userId()),eq("Test Staff"),eq("test@example.com"),isNull(),eq("hash"));
        verify(dao).createBranchUser(any(),eq(tenant),eq(branch),eq(created.tenantUserId()));
        verify(dao).grantPermissions(any(),argThat(perms -> perms.contains("orders:manage")));
    }
    @Test void rejectsInvitationAndReactivationWhenPlanHasNoFreeSeat() {
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
            () -> service.invite(tenant,req("WAITER"),auth)).getStatusCode());
        verify(dao,never()).createUser(any(),any(),any(),any(),any());
        UUID user=UUID.randomUUID(), membership=UUID.randomUUID();
        when(access.hasTenantWidePermission(auth,tenant,"staff:manage")).thenReturn(true);
        when(dao.lockEditableMembership(tenant,branch,user)).thenReturn(Optional.of(membership));
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
            () -> service.update(tenant,user,new UpdateStaffRequest(branch,"Staff",null,"WAITER","ACTIVE",null),auth)).getStatusCode());
        verify(dao,never()).updateStaff(any(),any(),any(),any(),any(),any(),any(),any());
    }
    @Test void checksAccessBeforeListingStaff() {
        service.list(tenant,branch,auth);
        var sequence = inOrder(access,dao);
        sequence.verify(access).requirePermission(auth,tenant,branch,"staff:read");
        sequence.verify(dao).list(tenant,branch,false);
    }
    @Test void passwordResetRequiresTenantWideManagementAndAnotherEditableAccount() {
        UUID user = UUID.randomUUID();
        var request = new ResetStaffPassword(branch, "synthetic-temporary");
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
            () -> service.resetPassword(tenant, user, request, auth)).getStatusCode());
        when(access.hasTenantWidePermission(auth, tenant, "staff:manage")).thenReturn(true);
        when(access.requirePermission(auth, tenant, branch, "staff:manage")).thenReturn(user);
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
            () -> service.resetPassword(tenant, user, request, auth)).getStatusCode());
        when(access.requirePermission(auth, tenant, branch, "staff:manage")).thenReturn(UUID.randomUUID());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
            () -> service.resetPassword(tenant, user, request, auth)).getStatusCode());
        verifyNoInteractions(passwords);
        when(dao.lockEditableMembership(tenant, branch, user)).thenReturn(Optional.of(UUID.randomUUID()));
        service.resetPassword(tenant, user, request, auth);
        verify(passwords).assign(user, "synthetic-temporary");
    }
    @Test void editRequiresTenantWideManagement(){
        UUID user=UUID.randomUUID();
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,()->service.update(tenant,user,new UpdateStaffRequest(branch,"Staff",null,"WAITER","INACTIVE",null),auth)).getStatusCode());
        verifyNoInteractions(dao);
    }
    @Test void protectedAccountCannotBeEdited(){
        when(access.hasTenantWidePermission(auth,tenant,"staff:manage")).thenReturn(true);
        UUID user=UUID.randomUUID();
        when(dao.lockEditableMembership(tenant,branch,user)).thenReturn(Optional.empty());
        assertEquals(HttpStatus.FORBIDDEN,assertThrows(ResponseStatusException.class,()->service.update(tenant,user,new UpdateStaffRequest(branch,"Staff",null,"WAITER","INACTIVE",null),auth)).getStatusCode());
        verify(dao,never()).updateStaff(any(),any(),any(),any(),any(),any(),any(),any());
    }
    @Test void editsSingleBranchAccountAndUsesInactiveStatus(){
        when(access.hasTenantWidePermission(auth,tenant,"staff:manage")).thenReturn(true);
        UUID user=UUID.randomUUID(),membership=UUID.randomUUID(),role=UUID.randomUUID();
        when(dao.lockEditableMembership(tenant,branch,user)).thenReturn(Optional.of(membership));
        when(dao.findRole(tenant,"WAITER")).thenReturn(role);
        var result=new StaffMember(user,"Staff","staff@example.com",null,"INACTIVE","Waiter","Main branch",false);
        when(dao.list(tenant,branch,false)).thenReturn(List.of(result));
        assertEquals(result,service.update(tenant,user,new UpdateStaffRequest(branch,"Staff",null,"WAITER","INACTIVE",null),auth));
        verify(dao).updateStaff(tenant,branch,membership,user,"Staff",null,"INACTIVE",role);
    }
}
