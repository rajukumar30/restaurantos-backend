package com.restaurantos.modules.staff;
import com.restaurantos.modules.orders.service.VisitBillingAccess;

import com.restaurantos.modules.analytics.OwnerAnalyticsController;
import com.restaurantos.modules.analytics.repository.OwnerAnalyticsDao;
import com.restaurantos.modules.analytics.service.impl.OwnerAnalyticsServiceImpl;
import com.restaurantos.modules.auth.JwtAuthenticationFilter;
import com.restaurantos.modules.auth.JwtService;
import com.restaurantos.modules.auth.repository.AuthDao;
import com.restaurantos.modules.auth.repository.PlatformAdminAccessDao;
import com.restaurantos.modules.growth.repository.GrowthDao;
import com.restaurantos.modules.orders.CheckoutController;
import com.restaurantos.modules.orders.OrderController;
import com.restaurantos.modules.orders.repository.CheckoutDao;
import com.restaurantos.modules.orders.repository.OrderQueryDao;
import com.restaurantos.modules.orders.service.impl.CheckoutServiceImpl;
import com.restaurantos.modules.orders.service.impl.OrderQueryServiceImpl;
import com.restaurantos.modules.platform.TenantFeatureAccess;
import com.restaurantos.modules.staff.repository.StaffBillingDao;
import com.restaurantos.modules.staff.repository.TenantAccessDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkspaceRoleBoundaryTest {
    private final UUID tenant = UUID.randomUUID();
    private final UUID otherTenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID otherBranch = UUID.randomUUID();
    private final UUID waiter = UUID.randomUUID();
    private final UUID cashier = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final AuthDao auth = mock(AuthDao.class);
    private final JwtService jwt = new JwtService("synthetic-local-test-key-not-for-use-in-prod", 60,
            "orvilo", "orvilo-workspace");
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        for (UUID user : List.of(waiter, cashier, owner)) {
            when(auth.activeUser(user)).thenReturn(true);
        }
        var permissions = mock(TenantAccessDao.class);
        when(permissions.activeBranchExists(tenant, branch)).thenReturn(true);
        when(permissions.activeBranchExists(tenant, otherBranch)).thenReturn(true);
        when(permissions.hasPermission(waiter, tenant, branch, "orders:read")).thenReturn(true);
        when(permissions.hasPermission(cashier, tenant, branch, "payments:read")).thenReturn(true);
        var billing = mock(StaffBillingDao.class);
        when(billing.cashier(tenant, branch, cashier)).thenReturn(true);
        var owners = mock(GrowthDao.class);
        when(owners.owner(tenant, owner)).thenReturn(true);
        var reports = mock(OwnerAnalyticsDao.class);
        when(reports.timezone(tenant, branch)).thenReturn("Asia/Kolkata");
        var access = new TenantAccessService(permissions);
        var features = mock(TenantFeatureAccess.class);
        var filter = new JwtAuthenticationFilter(jwt, mock(PlatformAdminAccessDao.class), auth, features, mock(com.restaurantos.modules.auth.PlatformAdminMfa.class));
        mvc = MockMvcBuilders.standaloneSetup(
                new OrderController(new OrderQueryServiceImpl(mock(OrderQueryDao.class), access, features, null), null),
                new CheckoutController(new CheckoutServiceImpl(mock(CheckoutDao.class), new VisitBillingAccess(access, billing, features), access, features, null), null),
                new OwnerAnalyticsController(new OwnerAnalyticsServiceImpl(reports, access, owners, features)))
            .addFilters((request, response, chain) -> {
                try {
                    filter.doFilter(request, response, (req, res) -> {
                        var authentication = SecurityContextHolder.getContext().getAuthentication();
                        var wrapped = new jakarta.servlet.http.HttpServletRequestWrapper(
                                (jakarta.servlet.http.HttpServletRequest) req) {
                            @Override
                            public java.security.Principal getUserPrincipal() {
                                return authentication;
                            }
                        };
                        chain.doFilter(wrapped, res);
                    });
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }).build();
    }

    @Test
    void rolesCanAccessTheirWorkspacesAndCannotReadAnotherBranchOrRestaurant() throws Exception {
        check(waiter, tenant, branch, "orders", 200);
        check(waiter, tenant, otherBranch, "orders", 403);
        check(waiter, otherTenant, branch, "orders", 403);
        check(waiter, tenant, branch, "checkout", 403);
        check(cashier, tenant, branch, "checkout", 200);
        check(cashier, tenant, otherBranch, "checkout", 403);
        check(cashier, otherTenant, branch, "checkout", 403);
        check(cashier, tenant, branch, "analytics", 403);
        check(owner, tenant, branch, "analytics", 200);
        check(owner, otherTenant, branch, "analytics", 403);
    }

    @Test
    void alreadyIssuedTokenStopsWorkingWhenAccountIsDisabled() throws Exception {
        String token = token(waiter);
        request(token, tenant, branch, "orders", 200);
        when(auth.activeUser(waiter)).thenReturn(false);
        request(token, tenant, branch, "orders", 403);
    }

    private void check(UUID user, UUID restaurant, UUID location, String endpoint, int expected) throws Exception {
        request(token(user), restaurant, location, endpoint, expected);
    }

    private String token(UUID user) {
        return jwt.issue(user, "staff@example.test", List.of());
    }

    private void request(String token, UUID restaurant, UUID location, String endpoint, int expected) throws Exception {
        mvc.perform(get("/api/v1/tenants/{tenant}/{endpoint}", restaurant, endpoint)
                .param("branchId", location.toString())
                .header("Authorization", "Bearer " + token))
            .andExpect(status().is(expected));
    }
}
