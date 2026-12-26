package com.restaurantos.modules.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.restaurantos.common.api.InvalidRequestHandler;
import com.restaurantos.modules.auth.service.AuthService;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LoginAttemptLimiterTest {
    private static final String LOGIN = "/api/v1/auth/login";
    private final AtomicLong clock = new AtomicLong();
    private final LoginAttemptLimiter limiter = new LoginAttemptLimiter(clock::get);
    private final AuthService service = mock(AuthService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AuthController(service, limiter))
        .setControllerAdvice(new InvalidRequestHandler()).build();

    @Test
    void invalidCredentialsShapeIsRejectedBeforeAuthentication() throws Exception {
        login("not-an-email", "example-password", "123456", 400);
        login("owner@example.invalid", "x".repeat(101), "123456", 400);
        login("owner@example.invalid", "example-password", "12345", 400);
        mvc.perform(post(LOGIN).contentType(MediaType.APPLICATION_JSON).content("{"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("Check the submitted details and try again."));
        verifyNoInteractions(service);
    }

    @Test
    void blocksCaseVariantsAfterTwelveAttemptsAndAllowsOtherAccounts() throws Exception {
        when(service.login(any())).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        for (int i = 0; i < 12; i++) {
            login("owner@example.invalid", "example-password", "123456", 401);
        }

        mvc.perform(post(LOGIN).contentType(MediaType.APPLICATION_JSON).content(
            """
            {"email":"OWNER@example.invalid","password":"example-password","authenticatorCode":"123456"}
            """))
            .andExpect(status().isTooManyRequests())
            .andExpect(header().string(HttpHeaders.RETRY_AFTER, "300"));

        login("manager@example.invalid", "example-password", "123456", 401);
        verify(service, times(13)).login(any());
        clock.addAndGet(Duration.ofMinutes(5).toNanos());
        login("owner@example.invalid", "example-password", "123456", 401);
        verify(service, times(14)).login(any());
    }

    @Test
    void whitespaceAndCaseVariantsShareTheSameRateLimit() {
        for (int i=0;i<12;i++) assertEquals(0,limiter.retryAfterSeconds("198.51.100.1","owner@example.invalid"));
        assertEquals(300,limiter.retryAfterSeconds("198.51.100.1"," OWNER@example.invalid "));
    }

    @Test
    void oneNetworkIsLimitedAcrossAccountsWithoutBlockingOtherNetworks() {
        for (int i = 0; i < 1200; i++) {
            long expected = i < 100 ? 0 : 300;
            assertEquals(expected, limiter.retryAfterSeconds("198.51.100.1", "guest" + i + "@example.invalid"));
        }
        assertEquals(0, limiter.retryAfterSeconds("203.0.113.9", "owner@example.invalid"));
    }

    @Test
    void oneNetworkCannotLockAnAccountForItsOwnerElsewhere() {
        for (int i = 0; i < 1200; i++) limiter.retryAfterSeconds("198.51.100.1", "owner@example.invalid");
        assertEquals(0, limiter.retryAfterSeconds("203.0.113.9", "owner@example.invalid"));
    }

    @Test
    void distributedGuessingOfOneAccountIsLimited() {
        for (int i = 0; i < 100; i++) {
            assertEquals(0, limiter.retryAfterSeconds("198.51.100." + i, "owner@example.invalid"));
        }
        assertEquals(300, limiter.retryAfterSeconds("203.0.113.9", "owner@example.invalid"));
        assertEquals(0, limiter.retryAfterSeconds("203.0.113.9", "manager@example.invalid"));
    }

    @Test
    void emitsOnePrivacySafeEventPerRule() {
        Logger logger = (Logger) LoggerFactory.getLogger(LoginAttemptLimiter.class);
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        logger.addAppender(captured);
        try {
            for (int i = 0; i < 105; i++) limiter.retryAfterSeconds("198.51.100.1", "guest" + i + "@example.invalid");
            assertEquals(1, captured.list.size());
            assertEquals("Security event action=LOGIN_THROTTLED rule=CLIENT_LIMIT windowSeconds=300",
                captured.list.getFirst().getFormattedMessage());
        } finally {
            logger.detachAppender(captured);
            captured.stop();
        }
    }

    private void login(String email, String password, String code, int expected) throws Exception {
        mvc.perform(post(LOGIN).contentType(MediaType.APPLICATION_JSON).content(
            """
            {"email":"%s","password":"%s","authenticatorCode":"%s"}
            """.formatted(email, password, code))).andExpect(status().is(expected));
    }
}
