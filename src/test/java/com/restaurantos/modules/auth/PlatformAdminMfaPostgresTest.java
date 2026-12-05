package com.restaurantos.modules.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurantos.RestaurantOsApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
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
    private static final UUID BACKUP = UUID.randomUUID();
    private static final String PASSWORD = "synthetic-mfa-password";
    private static final String SIGNER = "synthetic-orvilo-mfa-ci-key-for-isolated-tests";
    private static final String TEST_SEED = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    private static final String REPLACEMENT_SEED = "GIZTINJWG44DSMBRGIZTINJWG44DSMBR";
    private static final String BACKUP_SEED = "GM2DKNRXHA4TAMJSGM2DKNRXHA4TAMJS";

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
        registry.add("restaurantos.security.platform-mfa-seeds", () -> enrollments(TEST_SEED));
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
            var recovered = new PlatformAdminMfa(jdbc, json, "{\"" + ADMIN + "\":\"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567\"}", true);
            assertFalse(recovered.authorizes(ADMIN, enrollment));

            for (int i = 0; i < 4; i++) {
                login(ADMIN, PASSWORD, code).andExpect(status().isUnauthorized());
            }
            login(ADMIN, PASSWORD, code).andExpect(status().isTooManyRequests());
        } finally {
            remove(ADMIN, unenrolled);
        }
    }

    @Test
    void recoversWithNewEnrollmentAcrossASeparateBackendInstance() throws Exception {
        try {
            provision(ADMIN);
            provision(BACKUP);
            var adminSession = login(ADMIN, PASSWORD, code("12345678901234567890"))
                    .andExpect(status().isOk()).andReturn();
            var backupSession = login(BACKUP, PASSWORD, code("34567890123456789012"))
                    .andExpect(status().isOk()).andReturn();
            String oldAdminToken = accessToken(adminSession.getResponse().getContentAsString());
            String backupToken = accessToken(backupSession.getResponse().getContentAsString());
            audit(oldAdminToken).andExpect(status().isOk());
            audit(backupToken).andExpect(status().isOk());

            try (var replacement = new SpringApplicationBuilder(RestaurantOsApplication.class).run(
                    "--server.address=127.0.0.1", "--server.port=0",
                    "--spring.datasource.url=" + System.getenv("ORVILO_TEST_DATABASE"),
                    "--spring.datasource.username=orvilo", "--spring.datasource.password=test",
                    "--restaurantos.bootstrap.admin-email=", "--restaurantos.bootstrap.admin-password=",
                    "--restaurantos.billing.invoice-cron=-", "--restaurantos.billing.reminder-cron=-",
                    "--restaurantos.billing.email-enabled=false",
                    "--restaurantos.security.jwt-secret=" + SIGNER,
                    "--restaurantos.security.platform-mfa-seeds=" + enrollments(REPLACEMENT_SEED))) {
                int port = ((ServletWebServerApplicationContext) replacement).getWebServer().getPort();
                URI base = URI.create("http://127.0.0.1:" + port);
                try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
                    assertEquals(401, audit(http, base, oldAdminToken));
                    assertEquals(200, audit(http, base, backupToken));
                    var payload = Map.of("email", email(ADMIN), "password", PASSWORD,
                            "authenticatorCode", code("23456789012345678901"));
                    var request = HttpRequest.newBuilder(base.resolve("/api/v1/auth/login"))
                            .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
                    var recovered = http.send(request, HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, recovered.statusCode());
                    assertEquals(200, audit(http, base, accessToken(recovered.body())));
                }
            }
        } finally {
            remove(ADMIN, BACKUP);
        }
    }

    private static String enrollments(String adminSeed) {
        return "{\"" + ADMIN + "\":\"" + adminSeed + "\",\"" + BACKUP + "\":\"" + BACKUP_SEED + "\"}";
    }

    private static String code(String syntheticSeed) {
        return PlatformAdminMfa.totp(syntheticSeed.getBytes(StandardCharsets.US_ASCII),
                Instant.now().getEpochSecond() / 30);
    }

    private String accessToken(String body) throws Exception {
        return json.readTree(body).path("data").path("accessToken").asText();
    }

    private int audit(HttpClient client, URI base, String token) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve("/api/v1/platform/audit")).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private void remove(UUID... users) {
        for (UUID user : users) {
            jdbc.update("DELETE FROM platform_admins WHERE user_id=?", user);
            jdbc.update("DELETE FROM app_users WHERE id=?", user);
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
