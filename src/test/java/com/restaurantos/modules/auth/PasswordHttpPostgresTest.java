package com.restaurantos.modules.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real controllers, filter chain and database; only the mail server is replaced. */
@SpringBootTest(properties = {
    "restaurantos.security.jwt-secret=synthetic-orvilo-password-ci-key-for-isolated-tests",
    "restaurantos.security.platform-mfa-required=false",
    "restaurantos.password-reset.email-enabled=true",
    "restaurantos.password-reset.email-from=noreply@example.test",
    "restaurantos.password-reset.link-origin=https://app.example.test/",
    "restaurantos.bootstrap.admin-email=",
    "restaurantos.bootstrap.admin-password=",
    "restaurantos.billing.invoice-cron=-",
    "restaurantos.billing.reminder-cron=-",
    "restaurantos.billing.email-enabled=false"
})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class PasswordHttpPostgresTest {
    private static final String OLD = "synthetic-old-password", NEW = "synthetic-new-password";
    private final UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID(), waiter = UUID.randomUUID(), admin = UUID.randomUUID();
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder passwords;
    @MockitoBean JavaMailSender mail;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("ORVILO_TEST_DATABASE"));
        registry.add("spring.datasource.username", () -> "orvilo");
        registry.add("spring.datasource.password", () -> "test");
    }

    @BeforeEach void fixture() {
        String label = "test-" + tenant;
        jdbc.update("INSERT INTO tenants(id,name,slug,subdomain) VALUES(?,'Password fixture',?,?)", tenant, label, label);
        jdbc.update("INSERT INTO branches(id,tenant_id,name,branch_code) VALUES(?,?,'Main','MAIN')", branch, tenant);
        for (UUID user : new UUID[]{owner, waiter, admin})
            jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Password fixture',?,?)",
                user, email(user), passwords.encode(OLD));
        jdbc.update("INSERT INTO platform_admins(user_id) VALUES(?)", admin);
        member(owner, "OWNER", null);
        member(waiter, "STAFF", branch);
        jdbc.update("INSERT INTO permissions(permission_key) VALUES('staff:manage') ON CONFLICT(permission_key) DO NOTHING");
        jdbc.update("""
            INSERT INTO role_permissions(role_id,permission_id)
            SELECT r.id,p.id FROM roles r,permissions p WHERE r.tenant_id=? AND r.role_key='OWNER' AND p.permission_key='staff:manage'
            """, tenant);
    }

    @AfterEach void cleanup() {
        jdbc.update("DELETE FROM platform_admin_audit_logs WHERE tenant_id=?", tenant);
        jdbc.update("DELETE FROM user_roles WHERE tenant_id=?", tenant);
        jdbc.update("DELETE FROM role_permissions WHERE role_id IN (SELECT id FROM roles WHERE tenant_id=?)", tenant);
        jdbc.update("DELETE FROM roles WHERE tenant_id=?", tenant);
        jdbc.update("DELETE FROM branch_users WHERE tenant_id=?", tenant);
        jdbc.update("DELETE FROM tenant_users WHERE tenant_id=?", tenant);
        jdbc.update("DELETE FROM platform_admins WHERE user_id=?", admin);
        jdbc.update("DELETE FROM app_users WHERE id IN (?,?,?)", owner, waiter, admin);
        jdbc.update("DELETE FROM branches WHERE tenant_id=?", tenant);
        jdbc.update("DELETE FROM tenants WHERE id=?", tenant);
    }

    @Test void changingThePasswordEndsEverySessionOfOnlyThatPerson() throws Exception {
        String here = signIn(owner, OLD), elsewhere = signIn(owner, OLD), colleague = signIn(waiter, OLD);
        send("/api/v1/auth/password/change", null, Map.of("currentPassword", OLD, "newPassword", NEW)).andExpect(status().isForbidden());
        change(here, "synthetic-wrong-guess", NEW).andExpect(status().isBadRequest());
        change(here, OLD, "too-short").andExpect(status().isBadRequest());
        change(here, OLD, OLD).andExpect(status().isBadRequest());
        reachable(here, 200);
        change(here, OLD, NEW).andExpect(status().isOk());
        reachable(here, 401);
        reachable(elsewhere, 401);
        reachable(colleague, 200);
        login(owner, OLD).andExpect(status().isUnauthorized());
        Thread.sleep(1100); // Tokens issued within the second of the change are refused.
        reachable(signIn(owner, NEW), 200);
    }

    @Test void changeStopsUnlimitedGuessingFromAStolenSession() throws Exception {
        String stolen = signIn(owner, OLD);
        for (int i = 0; i < 12; i++) change(stolen, "synthetic-guess-" + i, NEW).andExpect(status().isBadRequest());
        change(stolen, OLD, NEW).andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
    }

    @Test void emailedLinkWorksOnceAndLooksTheSameForUnknownAccounts() throws Exception {
        String before = signIn(owner, OLD);
        String unknown = forgot("nobody-" + UUID.randomUUID() + "@example.test");
        assertEquals(unknown, forgot(email(admin)));
        assertEquals(unknown, forgot(email(owner).toUpperCase(java.util.Locale.ROOT)));
        forgot(email(owner)); // Within five minutes: no second message.
        String token = emailedToken();
        Thread.sleep(300);
        verify(mail, times(1)).send(any(SimpleMailMessage.class));
        assertEquals(0, count("SELECT count(*)::int FROM password_reset_tokens WHERE token_hash=?", token));

        reset(token, "too-short").andExpect(status().isBadRequest());
        reset("0".repeat(64), NEW).andExpect(status().isBadRequest());
        reset(token, NEW).andExpect(status().isOk());
        reset(token, "synthetic-replayed-password").andExpect(status().isBadRequest());
        reachable(before, 401);
        login(owner, NEW).andExpect(status().isOk());
        login(admin, OLD).andExpect(status().isOk());
    }

    @Test void expiredLinksAndInactiveAccountsAreRefusedAndFailedMailCanBeRetried() throws Exception {
        doThrow(new MailSendException("synthetic outage")).doNothing().when(mail).send(any(SimpleMailMessage.class));
        forgot(email(owner));
        verify(mail, timeout(5000)).send(any(SimpleMailMessage.class));
        Thread.sleep(300);
        assertEquals(0, count("SELECT count(*)::int FROM password_reset_tokens WHERE user_id=?", owner));
        forgot(email(owner));
        verify(mail, timeout(5000).times(2)).send(any(SimpleMailMessage.class));
        String token = emailedToken();
        jdbc.update("UPDATE app_users SET status='INACTIVE' WHERE id=?", owner);
        reset(token, NEW).andExpect(status().isBadRequest());
        jdbc.update("UPDATE app_users SET status='ACTIVE' WHERE id=?", owner);
        jdbc.update("UPDATE password_reset_tokens SET created_at=now()-interval '2 hours',expires_at=now()-interval '1 second' WHERE user_id=?", owner);
        reset(token, NEW).andExpect(status().isBadRequest());
        login(owner, OLD).andExpect(status().isOk());
    }

    @Test void ownerCanResetStaffButStaffCannotResetAnyone() throws Exception {
        String ownerToken = signIn(owner, OLD), waiterToken = signIn(waiter, OLD);
        var body = Map.of("branchId", branch, "temporaryPassword", NEW);
        send(staffPath(owner), waiterToken, body).andExpect(status().isForbidden());
        send(staffPath(owner), ownerToken, body).andExpect(status().isForbidden());
        send(staffPath(admin), ownerToken, body).andExpect(status().isForbidden());
        send(staffPath(waiter), ownerToken, body).andExpect(status().isOk());
        reachable(waiterToken, 401);
        reachable(ownerToken, 200);
        login(waiter, OLD).andExpect(status().isUnauthorized());
        login(waiter, NEW).andExpect(status().isOk());
    }

    @Test void onlyPlatformAdministratorsCanIssueAnAuditedOwnerLink() throws Exception {
        String adminToken = signIn(admin, OLD);
        send(ownerLink(owner), signIn(owner, OLD), Map.of()).andExpect(status().isForbidden());
        send(ownerLink(waiter), adminToken, Map.of()).andExpect(status().isNotFound());
        send(ownerLink(admin), adminToken, Map.of()).andExpect(status().isNotFound());
        String first = data(send(ownerLink(owner), adminToken, Map.of()).andExpect(status().isOk()), "token");
        String second = data(send(ownerLink(owner), adminToken, Map.of()).andExpect(status().isOk()), "token");
        reset(first, NEW).andExpect(status().isBadRequest());
        forgot(email(owner)); // An anonymous request must not cancel the administrator's link.
        emailedToken();
        reset(second, NEW).andExpect(status().isOk());
        login(owner, NEW).andExpect(status().isOk());
        assertEquals(0, count("SELECT count(*)::int FROM password_reset_tokens WHERE user_id=?", owner));
        assertEquals(2, count("SELECT count(*)::int FROM platform_admin_audit_logs WHERE action='OWNER_PASSWORD_RESET_ISSUED' AND tenant_id=?", tenant));
    }

    private void member(UUID user, String role, UUID roleBranch) {
        UUID membership = UUID.randomUUID(), roleId = UUID.randomUUID();
        jdbc.update("INSERT INTO tenant_users(id,tenant_id,user_id) VALUES(?,?,?)", membership, tenant, user);
        jdbc.update("INSERT INTO roles(id,tenant_id,role_key,display_name) VALUES(?,?,?,?)", roleId, tenant, role, role);
        if (roleBranch != null)
            jdbc.update("INSERT INTO branch_users(tenant_id,branch_id,tenant_user_id) VALUES(?,?,?)", tenant, roleBranch, membership);
        jdbc.update("INSERT INTO user_roles(tenant_id,tenant_user_id,role_id,branch_id) VALUES(?,?,?,?)", tenant, membership, roleId, roleBranch);
    }

    private String email(UUID user) { return user + "@example.test"; }
    private String staffPath(UUID user) { return "/api/v1/tenants/" + tenant + "/staff/" + user + "/password"; }
    private String ownerLink(UUID user) { return "/api/v1/platform/restaurants/" + tenant + "/owners/" + user + "/password-reset"; }
    private int count(String sql, Object argument) { return jdbc.queryForObject(sql, Integer.class, argument); }

    private ResultActions send(String path, String token, Object body) throws Exception {
        // Each fixture signs in from its own address, so the per-network limit does not join the tests together.
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))
            .with(http -> { http.setRemoteAddr("10." + (tenant.hashCode() & 255) + "." + (branch.hashCode() & 255) + ".1"); return http; });
        if (token != null) request.header("Authorization", "Bearer " + token);
        return mvc.perform(request);
    }
    private ResultActions login(UUID user, String password) throws Exception {
        return send("/api/v1/auth/login", null, Map.of("email", email(user), "password", password));
    }
    private String signIn(UUID user, String password) throws Exception {
        return data(login(user, password).andExpect(status().isOk()), "accessToken");
    }
    private ResultActions change(String token, String current, String next) throws Exception {
        return send("/api/v1/auth/password/change", token, Map.of("currentPassword", current, "newPassword", next));
    }
    private String forgot(String email) throws Exception {
        return send("/api/v1/auth/password/forgot", null, Map.of("email", email)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString().replaceAll("\"timestamp\":\"[^\"]*\"", "");
    }
    private ResultActions reset(String token, String password) throws Exception {
        return send("/api/v1/auth/password/reset", null, Map.of("token", token, "newPassword", password));
    }
    /** 200 means the session was accepted: a wrong password is only reported to a live session. */
    private void reachable(String token, int expected) throws Exception {
        change(token, "synthetic-session-probe", NEW).andExpect(status().is(expected == 200 ? 400 : expected));
    }
    private String emailedToken() {
        var message = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail, timeout(5000).atLeastOnce()).send(message.capture());
        assertArrayEquals(new String[]{email(owner)}, message.getValue().getTo());
        var link = java.util.regex.Pattern.compile("https://app\\.example\\.test/reset-password#([0-9a-f]{64})")
            .matcher(message.getValue().getText());
        assertTrue(link.find());
        return link.group(1);
    }
    private String data(ResultActions response, String field) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsString()).path("data").path(field).asText();
    }
}
