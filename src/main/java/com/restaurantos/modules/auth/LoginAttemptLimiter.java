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
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Per-process sign-in limits. No rule is shared by unrelated callers, so one network cannot
 * lock every restaurant out, and one network cannot lock an account out for its owner elsewhere.
 */
@Component
class LoginAttemptLimiter {
    private static final Logger log = LoggerFactory.getLogger(LoginAttemptLimiter.class);
    private static final long WINDOW_NANOS = Duration.ofMinutes(5).toNanos();
    private static final long SECOND_NANOS = Duration.ofSeconds(1).toNanos();
    private static final int MAX_KEYS = 50_000;

    private enum Rule {
        /** One network guessing one account. */
        CLIENT_ACCOUNT_LIMIT(12),
        /** One network trying many accounts; leaves room for a restaurant sharing one connection. */
        CLIENT_LIMIT(100),
        /** Many networks guessing one account. */
        ACCOUNT_LIMIT(100);

        private final int limit;

        Rule(int limit) { this.limit = limit; }
    }

    private final LongSupplier nanoTime;
    private final Mac signingKey;
    /** Evicts the least recently used key when full, so filling the map cannot refuse new callers. */
    private final Map<String, Integer> attempts = new LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > MAX_KEYS;
        }
    };
    private final EnumSet<Rule> reported = EnumSet.noneOf(Rule.class);
    private long windowStart;

    LoginAttemptLimiter() {
        this(System::nanoTime);
    }

    LoginAttemptLimiter(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
        this.windowStart = nanoTime.getAsLong();
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        try {
            signingKey = Mac.getInstance("HmacSHA256");
            signingKey.init(new SecretKeySpec(key, "HmacSHA256"));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not initialize sign-in limiter", exception);
        }
    }

    /** Returns zero when admitted, otherwise the remaining window in seconds. */
    synchronized long retryAfterSeconds(String client, String email) {
        long now = nanoTime.getAsLong();
        if (now - windowStart >= WINDOW_NANOS) {
            windowStart = now;
            attempts.clear();
            reported.clear();
        }

        String account = email.trim().toLowerCase(Locale.ROOT);
        Map<Rule, String> keys = new EnumMap<>(Rule.class);
        keys.put(Rule.CLIENT_ACCOUNT_LIMIT, key(Rule.CLIENT_ACCOUNT_LIMIT, client + '\n' + account));
        keys.put(Rule.CLIENT_LIMIT, key(Rule.CLIENT_LIMIT, client));
        keys.put(Rule.ACCOUNT_LIMIT, key(Rule.ACCOUNT_LIMIT, account));

        // Check every rule before counting, so refused attempts never consume another caller's allowance.
        for (var entry : keys.entrySet()) {
            if (attempts.getOrDefault(entry.getValue(), 0) >= entry.getKey().limit) {
                return reject(entry.getKey(), now);
            }
        }
        keys.values().forEach(key -> attempts.merge(key, 1, Integer::sum));
        return 0;
    }

    private String key(Rule rule, String value) {
        return rule.ordinal() + HexFormat.of().formatHex(
            signingKey.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    }

    private long reject(Rule rule, long now) {
        if (reported.add(rule)) {
            log.warn("Security event action=LOGIN_THROTTLED rule={} windowSeconds=300", rule);
        }
        return (WINDOW_NANOS - (now - windowStart) + SECOND_NANOS - 1) / SECOND_NANOS;
    }
}
