package com.restaurantos.modules.auth;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;

/** Shared limits for every password a person chooses or an owner assigns. */
public final class PasswordRules {
    private static final int MIN_CHARACTERS = 12;
    /** bcrypt ignores or refuses anything beyond 72 bytes. */
    private static final int MAX_BYTES = 72;

    private PasswordRules() {}

    public static void require(String password) {
        if (password == null || password.isBlank() || password.length() < MIN_CHARACTERS)
            throw invalid("Password must be at least 12 characters.");
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw invalid("Password must be at most 72 characters (fewer with emoji or non-English letters).");
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
