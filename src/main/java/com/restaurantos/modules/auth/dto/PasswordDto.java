package com.restaurantos.modules.auth.dto;

import jakarta.validation.constraints.*;

import java.time.Instant;

public final class PasswordDto {
    private PasswordDto() {}

    public record ChangePassword(@NotBlank @Size(max = 100) String currentPassword,
                                 @NotBlank @Size(max = 100) String newPassword) {
        @Override public String toString() { return "ChangePassword[REDACTED]"; }
    }

    public record ForgotPassword(@NotBlank @Email @Size(max = 255) String email) {}

    public record ResetPassword(@NotBlank @Pattern(regexp = "[0-9a-f]{64}") String token,
                                @NotBlank @Size(max = 100) String newPassword) {
        @Override public String toString() { return "ResetPassword[REDACTED]"; }
    }

    /** The raw token is returned once to the administrator and is never stored. */
    public record ResetLink(String email, String token, Instant expiresAt) {
        @Override public String toString() { return "ResetLink[REDACTED]"; }
    }
}
