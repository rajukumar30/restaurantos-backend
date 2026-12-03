package com.restaurantos.modules.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "restaurantos.security.jwt-secret=synthetic-orvilo-mfa-ci-key-for-isolated-tests",
    "restaurantos.bootstrap.admin-email=",
    "restaurantos.bootstrap.admin-password=",
    "restaurantos.billing.invoice-cron=-",
    "restaurantos.billing.reminder-cron=-",
    "restaurantos.billing.email-enabled=false"
})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "ORVILO_TEST_DATABASE", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/isolated")
class PlatformAdminMfaPostgresTest {
    private static final UUID ADMIN = UUID.randomUUID();
    private static final String PASSWORD = "synthetic-mfa-password";
    private static final String TEST_SEED = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @Autowired private ObjectMapper json;
    @Autowired private PlatformAdminMfa mfa;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("ORVILO_TEST_DATABASE"));
        registry.add("spring.datasource.username", () -> "orvilo");
        registry.add("spring.datasource.password", () -> "test");
        registry.add("restaurantos.security.platform-mfa-seeds", () -> "{\"" + ADMIN + "\":\"" + TEST_SEED + "\"}");
    }

    @Test
    void requiresMfaAndRejectsReplayAndSessionsFromBeforeRecovery() throws Exception {
        UUID unenrolled = UUID.randomUUID();
        try {
            provision(ADMIN);
            provision(unenrolled);
            login(ADMIN, "incorrect", null).andExpect(status().isUnauthorized());
            login(unenrolled, PASSWORD, null).andExpect(status().isForbidden());
            login(ADMIN, PASSWORD, null).andExpect(status().isPreconditionRequired());
            var oldSession = jwt.issue(ADMIN, email(ADMIN), List.of("PLATFORM_ADMIN"));
            audit(oldSession).andExpect(status().isUnauthorized());

            String code = PlatformAdminMfa.totp("12345678901234567890".getBytes(StandardCharsets.US_ASCII),
                    Instant.now().getEpochSecond() / 30);
            var result = login(ADMIN, PASSWORD, code).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.accessToken").isNotEmpty()).andReturn();
            var token = json.readTree(result.getResponse().getContentAsString()).path("data").path("accessToken").asText();
            audit(token).andExpect(status().isOk());
            String enrollment = jwt.parse(token).get("platformMfa", String.class);
            assertTrue(mfa.authorizes(ADMIN, enrollment));
            var recovered = new PlatformAdminMfa(jdbc, json, "{\"" + ADMIN + "\":\"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567\"}");
            assertFalse(recovered.authorizes(ADMIN, enrollment));

            for (int i = 0; i < 4; i++) {
                login(ADMIN, PASSWORD, code).andExpect(status().isUnauthorized());
            }
            login(ADMIN, PASSWORD, code).andExpect(status().isTooManyRequests());
        } finally {
            for (UUID user : List.of(ADMIN, unenrolled)) {
                jdbc.update("DELETE FROM platform_admins WHERE user_id=?", user);
                jdbc.update("DELETE FROM app_users WHERE id=?", user);
            }
        }
    }

    private void provision(UUID user) {
        jdbc.update("INSERT INTO app_users(id,name,email,password_hash) VALUES(?,'Test platform admin',?,?)",
                user, email(user), passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO platform_admins(user_id) VALUES(?)", user);
    }

    private ResultActions login(UUID user, String password, String code) throws Exception {
        var payload = new java.util.HashMap<>(Map.of("email", email(user), "password", password));
        if (code != null) payload.put("authenticatorCode", code);
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload)));
    }

    private ResultActions audit(String token) throws Exception {
        return mvc.perform(get("/api/v1/platform/audit").header("Authorization", "Bearer " + token));
    }

    private String email(UUID user) {
        return user + "@example.test";
    }
}
