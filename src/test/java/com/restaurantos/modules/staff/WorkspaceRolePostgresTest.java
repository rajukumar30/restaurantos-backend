package com.restaurantos.modules.staff;

import com.restaurantos.modules.auth.JwtService;
import com.restaurantos.modules.platform.repository.RestaurantOnboardingDao;
import com.restaurantos.modules.platform.repository.PlatformSubscriptionDao;
import com.restaurantos.modules.realtime.security.RealtimeChannelInterceptor;
import com.restaurantos.modules.staff.dto.StaffAdminDto.InviteStaffRequest;
import com.restaurantos.modules.staff.dto.StaffAdminDto.UpdateStaffRequest;
import com.restaurantos.modules.staff.service.StaffAdministrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "restaurantos.security.jwt-secret=synthetic-orvilo-ci-key-only-for-isolated-database",
    "restaurantos.bootstrap.admin-email=",
    "restaurantos.bootstrap.admin-password=",
    "restaurantos.billing.invoice-cron=-",
    "restaurantos.billing.reminder-cron=-",
    "restaurantos.billing.email-enabled=false"
})
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class WorkspaceRolePostgresTest {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private JwtService jwt;
    @Autowired private StaffAdministrationService staff;
    @Autowired private RestaurantOnboardingDao onboarding;
    @Autowired private PlatformSubscriptionDao subscriptions;
    @Autowired private RealtimeChannelInterceptor realtime;

    private static final UUID PLATFORM_USER = UUID.randomUUID();
    private final UUID tenant = UUID.randomUUID();
    private final UUID otherTenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID sibling = UUID.randomUUID();
    private final UUID foreignBranch = UUID.randomUUID();
    private final UUID plan = UUID.randomUUID();

    private record StaffRole(String name, UUID user, UUID membership, boolean canReadBills) {}

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("ORVILO_TEST_DATABASE"));
        registry.add("spring.datasource.username", () -> "orvilo");
        registry.add("spring.datasource.password", () -> "test");
        registry.add("restaurantos.security.platform-mfa-seeds",
                () -> "{\"" + PLATFORM_USER + "\":\"GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ\"}");
    }

    @BeforeEach
    void seedVenues() {
        jdbc.update("""
            INSERT INTO platform_subscription_plans(id,name,monthly_price_paise,annual_price_paise,status)
            VALUES(?,?,0,0,'ACTIVE')
            """, plan, "Access matrix " + plan);
        for (String feature : List.of("QR_MENU", "GUEST_ORDERING", "KITCHEN_DISPLAY", "WAITER_DASHBOARD", "OWNER_ANALYTICS")) {
            jdbc.update("INSERT INTO platform_plan_features(plan_id,feature_key,enabled) VALUES(?,?,TRUE)", plan, feature);
        }
        seedTenant(tenant);
        seedTenant(otherTenant);
        seedOrder(tenant, branch, "MAIN", "MATRIX-MAIN");
        seedOrder(tenant, sibling, "SECOND", "MATRIX-SECOND");
        seedOrder(otherTenant, foreignBranch, "OTHER", "MATRIX-OTHER");
    }

    @Test
    void ownerCanOperateAloneAndDoesNotConsumeTheStaffSeat() throws Exception {
        jdbc.update("UPDATE platform_subscription_plans SET staff_seat_limit=1,branch_limit=2 WHERE id=?", plan);
        UUID owner = owner(tenant);
        String token = token(owner);
        request(token,tenant,branch,"orders").andExpect(status().isOk());
        request(token,tenant,branch,"checkout").andExpect(status().isOk());
        assertTrue(subscriptions.hasFreeStaffSeat(tenant));
        assertFalse(subscriptions.hasFreeBranch(tenant));

        invite(owner,"WAITER",false);
        assertFalse(subscriptions.hasFreeStaffSeat(tenant));
        assertTrue(subscriptions.hasFreeStaffSeat(otherTenant));
        assertTrue(subscriptions.hasFreeBranch(otherTenant));
    }

    @Test
    void ownerCanDelegateAndRevokeManualPaymentsForOneBranch() throws Exception {
        UUID owner = owner(tenant);
        StaffRole waiter = invite(owner, "WAITER", false);
        String waiterToken = token(waiter.user());
        var ownerAuth = new UsernamePasswordAuthenticationToken(owner, null, List.of());
        UUID visit = jdbc.queryForObject("SELECT id FROM table_visits WHERE tenant_id=? AND branch_id=?",
                UUID.class, tenant, branch);
        String base = "/api/v1/tenants/" + tenant;
        String checkout = base + "/checkout/" + visit;
        String branchBody = "{\"branchId\":\"" + branch + "\"}";
        request(waiterToken,tenant,branch,"checkout").andExpect(status().isForbidden());

        var granted = staff.update(tenant,waiter.user(),
                new UpdateStaffRequest(branch,"Waiter",null,"WAITER","ACTIVE",true),ownerAuth);
        assertTrue(granted.canRecordManualPayment());
        mvc.perform(get(base + "/staff-operations/access").param("branchId",branch.toString())
                .header("Authorization","Bearer " + waiterToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.canRecordManualPayment").value(true));
        request(waiterToken,tenant,branch,"checkout").andExpect(status().isOk());
        request(waiterToken,tenant,sibling,"checkout").andExpect(status().isForbidden());
        request(waiterToken,otherTenant,foreignBranch,"checkout").andExpect(status().isForbidden());
        request(waiterToken,tenant,branch,"checkout-settings").andExpect(status().isForbidden());
        mvc.perform(get(base + "/branches/" + branch + "/closeout")
                .param("from","2026-01-01T00:00:00Z").param("to","2026-01-01T12:00:00Z")
                .header("Authorization","Bearer " + waiterToken)).andExpect(status().isForbidden());

        mvc.perform(post(checkout + "/begin").contentType(MediaType.APPLICATION_JSON).content(branchBody)
                .header("Authorization","Bearer " + waiterToken)).andExpect(status().isOk());
        mvc.perform(post(checkout + "/resume").contentType(MediaType.APPLICATION_JSON).content(branchBody)
                .header("Authorization","Bearer " + waiterToken)).andExpect(status().isForbidden());
        String payment = """
                {"branchId":"%s","paymentKey":"%s","method":"CASH","amount":50}
                """.formatted(branch,UUID.randomUUID());
        for (int attempt=0; attempt<2; attempt++) {
            mvc.perform(post(checkout + "/confirm").contentType(MediaType.APPLICATION_JSON).content(payment)
                    .header("Authorization","Bearer " + waiterToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.bill.status").value("PAID"));
        }
        assertEquals(List.of(waiter.user()),jdbc.queryForList(
                "SELECT recorded_by FROM table_bill_payments WHERE tenant_id=? AND visit_id=?",UUID.class,tenant,visit));
        assertFalse(staff.update(tenant,waiter.user(),
                new UpdateStaffRequest(branch,"Waiter",null,"WAITER","ACTIVE",false),ownerAuth).canRecordManualPayment());
        request(waiterToken,tenant,branch,"checkout").andExpect(status().isForbidden());
        assertEquals(2,jdbc.queryForObject("""
                SELECT count(*) FROM branch_manual_payment_access_audit
                WHERE tenant_id=? AND branch_id=? AND tenant_user_id=? AND changed_by=?
                """,Integer.class,tenant,branch,waiter.membership(),owner));
    }

    @Test
    void currentSessionUsesChangedRoleAndBranchAssignment() throws Exception {
        UUID owner = owner(tenant);
        StaffRole manager = invite(owner, "MANAGER", true);
        var ownerAuth = new UsernamePasswordAuthenticationToken(owner,null,List.of());
        String token = token(manager.user());
        String base = "/api/v1/tenants/" + tenant;
        UUID order = jdbc.queryForObject("UPDATE restaurant_orders SET status='READY' WHERE tenant_id=? AND branch_id=? RETURNING id",
                UUID.class,tenant,branch);

        mvc.perform(get(base + "/staff-operations/access").param("branchId",branch.toString())
                .header("Authorization","Bearer " + token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roles[0]").value("MANAGER"));
        String serve = """
                {"branchId":"%s","status":"SERVED"}
                """.formatted(branch);
        mvc.perform(patch(base + "/orders/" + order + "/status").contentType(MediaType.APPLICATION_JSON).content(serve)
                .header("Authorization","Bearer " + token)).andExpect(status().isOk());
        request(token,tenant,branch,"checkout").andExpect(status().isOk());

        staff.update(tenant,manager.user(),new UpdateStaffRequest(branch,"General staff",null,"STAFF","ACTIVE",null),ownerAuth);
        mvc.perform(get(base + "/staff-operations/access").param("branchId",branch.toString())
                .header("Authorization","Bearer " + token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roles[0]").value("STAFF"))
                .andExpect(jsonPath("$.data.permissions.length()").value(1))
                .andExpect(jsonPath("$.data.permissions[0]").value("orders:read"));
        request(token,tenant,branch,"orders").andExpect(status().isOk());
        request(token,tenant,branch,"checkout").andExpect(status().isForbidden());
        mvc.perform(patch(base + "/orders/" + order + "/status").contentType(MediaType.APPLICATION_JSON).content(serve)
                .header("Authorization","Bearer " + token)).andExpect(status().isForbidden());

        jdbc.update("UPDATE branch_users SET status='INACTIVE' WHERE tenant_id=? AND branch_id=? AND tenant_user_id=?",
                tenant,branch,manager.membership());
        mvc.perform(get(base + "/staff-operations/branches").header("Authorization","Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        request(token,tenant,branch,"orders").andExpect(status().isForbidden());
    }

    @Test
    void rolesCanReadOnlyTheirOwnRestaurantAndAuthorizedBranches() throws Exception {
        UUID owner = owner(tenant);
        UUID otherOwner = owner(otherTenant);
        for (StaffRole role : List.of(
                invite(owner, "MANAGER", true), invite(owner, "CASHIER", true),
                invite(owner, "KITCHEN", false), invite(owner, "WAITER", false),
                invite(owner, "STAFF", false))) {
            String token = token(role.user());
            request(token, tenant, branch, "orders").andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(1))
                    .andExpect(jsonPath("$.data[0].orderNumber").value("MATRIX-MAIN"));
            request(token, tenant, sibling, "orders").andExpect(status().isForbidden());
            request(token, otherTenant, foreignBranch, "orders").andExpect(status().isForbidden());
            request(token, tenant, branch, "checkout").andExpect(status().is(role.canReadBills() ? 200 : 403));
            request(token, tenant, sibling, "checkout").andExpect(status().isForbidden());
            request(token, otherTenant, foreignBranch, "checkout").andExpect(status().isForbidden());
            request(token, tenant, branch, "analytics").andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/platform/audit").header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
        }

        String ownerToken = token(owner);
        request(ownerToken, tenant, sibling, "orders").andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].orderNumber").value("MATRIX-SECOND"));
        request(ownerToken, tenant, sibling, "checkout").andExpect(status().isOk());
        request(ownerToken, tenant, sibling, "analytics").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orders").value(1));
        request(ownerToken, otherTenant, foreignBranch, "analytics").andExpect(status().isForbidden());
        request(token(otherOwner), otherTenant, foreignBranch, "orders").andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].orderNumber").value("MATRIX-OTHER"));
        mvc.perform(get("/api/v1/tenants/{tenant}/orders", tenant).param("branchId", branch.toString()))
                .andExpect(status().isForbidden());
    }

    @Test
    void deactivatedBranchMembershipAndAccountStopExistingSessions() throws Exception {
        StaffRole cashier = invite(owner(tenant), "CASHIER", true);
        String token = token(cashier.user());
        String socket = UUID.randomUUID().toString();
        var connect = StompHeaderAccessor.create(StompCommand.CONNECT);
        connect.setSessionId(socket);
        connect.setSessionAttributes(new HashMap<>());
        connect.setNativeHeader("Authorization", "Bearer " + token);
        realtime.preSend(frame(connect), null);

        var subscription = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        subscription.setSessionId(socket);
        subscription.setSessionAttributes(connect.getSessionAttributes());
        subscription.setUser(connect.getUser());
        subscription.setSubscriptionId("billing");

        var outbound = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        outbound.setSessionId(socket);
        outbound.setSubscriptionId("billing");
        outbound.setDestination(billingTopic(tenant, branch));
        Message<byte[]> delivery = MessageBuilder.createMessage(new byte[0], outbound.getMessageHeaders());
        try {
            subscription.setDestination(billingTopic(tenant, sibling));
            assertThrows(SecurityException.class, () -> realtime.preSend(frame(subscription), null));
            subscription.setDestination(billingTopic(otherTenant, foreignBranch));
            assertThrows(SecurityException.class, () -> realtime.preSend(frame(subscription), null));
            subscription.setDestination(billingTopic(tenant, branch));
            assertNotNull(realtime.preSend(frame(subscription), null));
            assertNotNull(realtime.authorizeOutbound(delivery));
            request(token, tenant, branch, "checkout").andExpect(status().isOk());

            jdbc.update("DELETE FROM user_roles WHERE tenant_user_id=? AND branch_id=?", cashier.membership(), branch);
            request(token, tenant, branch, "checkout").andExpect(status().isForbidden());
            assertNull(realtime.authorizeOutbound(delivery));
            jdbc.update("""
                INSERT INTO user_roles(tenant_id,tenant_user_id,role_id,branch_id)
                SELECT tenant_id,?,id,? FROM roles WHERE tenant_id=? AND role_key='CASHIER'
                """, cashier.membership(), branch, tenant);

            jdbc.update("UPDATE branch_users SET status='INACTIVE' WHERE tenant_user_id=? AND branch_id=?", cashier.membership(), branch);
            request(token, tenant, branch, "checkout").andExpect(status().isForbidden());
            assertNull(realtime.authorizeOutbound(delivery));

            jdbc.update("UPDATE branch_users SET status='ACTIVE' WHERE tenant_user_id=? AND branch_id=?", cashier.membership(), branch);
            assertNotNull(realtime.authorizeOutbound(delivery));
            jdbc.update("UPDATE app_users SET status='INACTIVE' WHERE id=?", cashier.user());
            request(token, tenant, branch, "orders").andExpect(status().isForbidden());
            assertNull(realtime.authorizeOutbound(delivery));
        } finally {
            realtime.disconnected(new SessionDisconnectEvent(this, delivery, socket, CloseStatus.NORMAL));
        }
    }

    @Test
    void logoutRevokesOnlyTheSignedOutSessionForHttpAndRealtime() throws Exception {
        StaffRole cashier = invite(owner(tenant), "CASHIER", true);
        String token = token(cashier.user());
        String otherSession = token(cashier.user());
        String socket = UUID.randomUUID().toString();
        var connect = StompHeaderAccessor.create(StompCommand.CONNECT);
        connect.setSessionId(socket);
        connect.setSessionAttributes(new HashMap<>());
        connect.setNativeHeader("Authorization", "Bearer " + token);
        realtime.preSend(frame(connect), null);
        var outbound = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        outbound.setSessionId(socket);
        outbound.setSubscriptionId("billing");
        outbound.setDestination(billingTopic(tenant, branch));
        var delivery = MessageBuilder.createMessage(new byte[0], outbound.getMessageHeaders());
        try {
            assertNotNull(realtime.authorizeOutbound(delivery));
            mvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());
            request(token, tenant, branch, "checkout").andExpect(status().isUnauthorized());
            request(otherSession, tenant, branch, "checkout").andExpect(status().isOk());
            assertNull(realtime.authorizeOutbound(delivery));
            assertThrows(SecurityException.class, () -> realtime.preSend(frame(connect), null));
        } finally {
            realtime.disconnected(new SessionDisconnectEvent(this, delivery, socket, CloseStatus.NORMAL));
        }
    }

    @Test
    void platformAuditExportRequiresCurrentPlatformAccess() throws Exception {
        UUID user = PLATFORM_USER;
        onboarding.insertOwner(user, "Platform operator", user + "@example.test", null, "fixture");
        jdbc.update("INSERT INTO platform_admins(user_id) VALUES(?)", user);
        String token = jwt.issue(user, user + "@example.test", List.of("PLATFORM_ADMIN"),
                "6ed645ef0e1abea1bf1e4e935ff04f9e18d39812387f63cda3415b46240f0405");
        mvc.perform(get("/api/v1/platform/audit").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        request(token, tenant, branch, "orders").andExpect(status().isForbidden());
        jdbc.update("UPDATE platform_admins SET status='INACTIVE' WHERE user_id=?", user);
        mvc.perform(get("/api/v1/platform/audit").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    private void seedTenant(UUID id) {
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain) VALUES(?,'Access matrix',?,?)",
                id, id.toString(), id.toString());
        jdbc.update("""
            INSERT INTO platform_restaurant_subscriptions(tenant_id,plan_id,billing_cycle,starts_on)
            VALUES(?,?,'MONTHLY',CURRENT_DATE - 1)
            """, id, plan);
    }

    private void seedOrder(UUID restaurant, UUID location, String code, String number) {
        UUID table = UUID.randomUUID(), visit = UUID.randomUUID();
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,?,?)", location, restaurant, code, code);
        jdbc.update("""
           INSERT INTO restaurant_tables(id,tenant_id,branch_id,table_number,display_name,qr_token)
           VALUES(?,?,?,'1','Test table',?)
           """, table, restaurant, location, table.toString());
        jdbc.update("INSERT INTO table_visits(id,tenant_id,branch_id,table_id,bill_number) VALUES(?,?,?,?,?)",
                visit, restaurant, location, table, visit.toString());
        jdbc.update("""
           INSERT INTO restaurant_orders(tenant_id,branch_id,table_id,order_number,total_amount,table_visit_id,status)
           VALUES(?,?,?,?,50,?,'SERVED')
           """, restaurant, location, table, number, visit);
    }

    private UUID owner(UUID restaurant) {
        UUID user = UUID.randomUUID(), membership = UUID.randomUUID(), role = UUID.randomUUID();
        onboarding.insertOwner(user, "Owner", user + "@example.test", null, "fixture");
        onboarding.insertTenantMember(membership, restaurant, user);
        onboarding.insertOwnerRole(role, restaurant);
        onboarding.grantAllPermissions(role);
        onboarding.assignOwnerRole(restaurant, membership, role);
        return user;
    }

    private StaffRole invite(UUID owner, String role, boolean canReadBills) {
        var invite = new InviteStaffRequest(role, UUID.randomUUID() + "@example.test",
                null, "synthetic-test-password", branch, role);
        var result = staff.invite(tenant, invite, new UsernamePasswordAuthenticationToken(owner, null, List.of()));
        return new StaffRole(role, result.userId(), result.tenantUserId(), canReadBills);
    }

    private String token(UUID id) {
        return jwt.issue(id, id + "@example.test", List.of());
    }

    private ResultActions request(String token, UUID restaurant, UUID location, String endpoint) throws Exception {
        return mvc.perform(get("/api/v1/tenants/{tenant}/{endpoint}", restaurant, endpoint)
                .param("branchId", location.toString()).header("Authorization", "Bearer " + token));
    }

    private static String billingTopic(UUID restaurant, UUID location) {
        return "/topic/tenants/" + restaurant + "/branches/" + location + "/billing";
    }

    private static Message<byte[]> frame(StompHeaderAccessor headers) {
        headers.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
    }
}
