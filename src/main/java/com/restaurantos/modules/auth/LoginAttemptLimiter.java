package com.restaurantos.modules.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;

@Component
class LoginAttemptLimiter {
    private static final Logger log = LoggerFactory.getLogger(LoginAttemptLimiter.class);
    private static final long WINDOW_NANOS = Duration.ofMinutes(5).toNanos();
    private static final long SECOND_NANOS = Duration.ofSeconds(1).toNanos();
    private static final int ACCOUNT_LIMIT = 12;
    private static final int PROCESS_LIMIT = 1200;

    private enum Rule { ACCOUNT_LIMIT, PROCESS_LIMIT }

    private final LongSupplier nanoTime;
    private final Mac accountKey;
    private final Map<String, Integer> attempts = new HashMap<>();
    private final EnumSet<Rule> reported = EnumSet.noneOf(Rule.class);
    private long windowStart;
    private int admitted;

    LoginAttemptLimiter() {
        this(System::nanoTime);
    }

    LoginAttemptLimiter(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
        this.windowStart = nanoTime.getAsLong();
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        try {
            accountKey = Mac.getInstance("HmacSHA256");
            accountKey.init(new SecretKeySpec(key, "HmacSHA256"));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not initialize sign-in limiter", exception);
        }
    }

    /** Returns zero when admitted, otherwise the remaining window in seconds. */
    synchronized long retryAfterSeconds(String email) {
        long now = nanoTime.getAsLong();
        if (now - windowStart >= WINDOW_NANOS) {
            windowStart = now;
            attempts.clear();
            reported.clear();
            admitted = 0;
        }

        if (admitted >= PROCESS_LIMIT) {
            return reject(Rule.PROCESS_LIMIT, now);
        }
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        String key = HexFormat.of().formatHex(
            accountKey.doFinal(normalizedEmail.getBytes(StandardCharsets.UTF_8)));
        int count = attempts.getOrDefault(key, 0);
        if (count >= ACCOUNT_LIMIT) {
            return reject(Rule.ACCOUNT_LIMIT, now);
        }

        attempts.put(key, count + 1);
        admitted++;
        return 0;
    }

    private long reject(Rule rule, long now) {
        if (reported.add(rule)) {
            log.warn("Security event action=LOGIN_THROTTLED rule={} windowSeconds=300", rule);
        }
        return (WINDOW_NANOS - (now - windowStart) + SECOND_NANOS - 1) / SECOND_NANOS;
    }
}
