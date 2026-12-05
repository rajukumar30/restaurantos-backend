package com.restaurantos.modules.auth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class PlatformAdminMfa {
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int ATTEMPT_LIMIT = 5;
    private static final int WINDOW_SECONDS = 300;
    private static final int STEP_SECONDS = 30;
    private final JdbcTemplate jdbc;
    private static final String TEMPORARY_ENROLLMENT = "mfa-temporarily-disabled";
    private final Map<UUID, Enrollment> enrollments;
    private final boolean required;

    private record Enrollment(byte[] secret, String id) {}
    private record State(long lastStep, Instant windowStartedAt, int attempts) {}

    public enum Status { VERIFIED, TEMPORARILY_DISABLED, CODE_REQUIRED, INVALID_CODE, RATE_LIMITED, NOT_ENROLLED }

    public record Result(Status status, String enrollmentId) {
        private Result(Status status) {
            this(status, null);
        }
    }

    public PlatformAdminMfa(JdbcTemplate jdbc, ObjectMapper json,
                            @Value("${restaurantos.security.platform-mfa-seeds:}") String configuration,
                            @Value("${restaurantos.security.platform-mfa-required:true}") boolean required) {
        this.jdbc = jdbc;
        this.required = required;
        var configured = new HashMap<UUID, Enrollment>();
        if (!configuration.isBlank()) {
            try {
                var seeds = json.readValue(configuration, new TypeReference<Map<UUID, String>>() {});
                for (var entry : seeds.entrySet()) {
                    byte[] secret = decode(entry.getValue());
                    var id = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(secret));
                    if (configured.values().stream().anyMatch(enrollment -> enrollment.id().equals(id))) {
                        throw new IllegalArgumentException("Duplicate MFA seed");
                    }
                    configured.put(entry.getKey(), new Enrollment(secret, id));
                }
            } catch (Exception ignored) {
                // Parsing errors can include the sensitive configuration value.
                throw new IllegalStateException("Invalid platform administrator MFA configuration");
            }
        }
        this.enrollments = Map.copyOf(configured);
    }

    public boolean authorizes(UUID userId, String enrollmentId) {
        if (TEMPORARY_ENROLLMENT.equals(enrollmentId)) return !required;
        var enrollment = enrollments.get(userId);
        return enrollment != null && enrollment.id().equals(enrollmentId);
    }

    // Commit rejected attempts independently of the read-only login transaction.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Result verify(UUID userId, String code) {
        if (!required) return new Result(Status.TEMPORARILY_DISABLED, TEMPORARY_ENROLLMENT);
        var enrollment = enrollments.get(userId);
        if (enrollment == null) return new Result(Status.NOT_ENROLLED);
        if (code == null) return new Result(Status.CODE_REQUIRED);

        var now = Instant.now();
        jdbc.update("""
            INSERT INTO platform_admin_mfa_state (user_id,enrollment_id,window_started_at)
            VALUES (?,?,?) ON CONFLICT DO NOTHING
            """, userId, enrollment.id(), Timestamp.from(now));
        var state = jdbc.queryForObject("""
            SELECT last_step,window_started_at,attempts FROM platform_admin_mfa_state
            WHERE user_id=? AND enrollment_id=? FOR UPDATE
            """, (rs, ignored) -> new State(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getInt(3)),
                userId, enrollment.id());
        boolean newWindow = !now.isBefore(state.windowStartedAt().plusSeconds(WINDOW_SECONDS));
        int attempts = newWindow ? 0 : state.attempts();
        if (attempts >= ATTEMPT_LIMIT) return new Result(Status.RATE_LIMITED);

        long currentStep = now.getEpochSecond() / STEP_SECONDS;
        long acceptedStep = state.lastStep();
        for (long candidate = currentStep - 1; candidate <= currentStep + 1; candidate++) {
            if (candidate > acceptedStep && MessageDigest.isEqual(
                    totp(enrollment.secret(), candidate).getBytes(StandardCharsets.US_ASCII),
                    code.getBytes(StandardCharsets.US_ASCII))) {
                acceptedStep = candidate;
            }
        }
        jdbc.update("""
            UPDATE platform_admin_mfa_state SET attempts=?, window_started_at=?, last_step=?
            WHERE user_id=? AND enrollment_id=?
            """, attempts + 1, Timestamp.from(newWindow ? now : state.windowStartedAt()), acceptedStep, userId, enrollment.id());
        return acceptedStep > state.lastStep()
                ? new Result(Status.VERIFIED, enrollment.id()) : new Result(Status.INVALID_CODE);
    }

    private static byte[] decode(String encoded) {
        if (encoded == null || !encoded.matches("[A-Z2-7]{32}")) {
            throw new IllegalArgumentException("Expected a 160-bit Base32 seed");
        }
        byte[] decoded = new byte[20];
        int bits = 0;
        int buffer = 0;
        int index = 0;
        for (int i = 0; i < encoded.length(); i++) {
            buffer = (buffer << 5) | BASE32.indexOf(encoded.charAt(i));
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                decoded[index++] = (byte) (buffer >>> bits);
            }
        }
        return decoded;
    }

    static String totp(byte[] secret, long step) {
        try {
            var mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(step).array());
            int offset = hash[hash.length - 1] & 0x0f;
            int value = ByteBuffer.wrap(hash, offset, Integer.BYTES).getInt() & Integer.MAX_VALUE;
            return String.format(Locale.ROOT, "%06d", value % 1_000_000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Authenticator verification unavailable", e);
        }
    }
}
