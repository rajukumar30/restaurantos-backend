package com.restaurantos.modules.auth;

import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.common.web.ClientAddress;
import com.restaurantos.modules.auth.dto.PasswordDto.*;
import com.restaurantos.modules.auth.service.PasswordService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/password")
public class PasswordController {
    private final PasswordService service;
    private final LoginAttemptLimiter attempts;

    PasswordController(PasswordService service, LoginAttemptLimiter attempts) {
        this.service = service;
        this.attempts = attempts;
    }

    @PostMapping("/change")
    public ApiResponse<Void> change(@Valid @RequestBody ChangePassword request, Authentication authentication,
                                    HttpServletRequest http, HttpServletResponse response) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID userId))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Workspace session required");
        // A stolen session must not allow unlimited guessing of the current password.
        limit(http, response, "change:" + userId);
        service.change(userId, request.currentPassword(), request.newPassword());
        return ApiResponse.success("Password changed. Sign in again.", null);
    }

    @PostMapping("/forgot")
    public ApiResponse<Void> forgot(@Valid @RequestBody ForgotPassword request,
                                    HttpServletRequest http, HttpServletResponse response) {
        limit(http, response, "forgot:" + request.email());
        service.requestEmailReset(request.email().trim());
        return ApiResponse.success("If this email has an Orvilo account, a reset link is on its way.", null);
    }

    @PostMapping("/reset")
    public ApiResponse<Void> reset(@Valid @RequestBody ResetPassword request,
                                   HttpServletRequest http, HttpServletResponse response) {
        limit(http, response, "reset:" + request.token());
        service.redeem(request.token(), request.newPassword());
        return ApiResponse.success("Password changed. Sign in with your new password.", null);
    }

    private void limit(HttpServletRequest http, HttpServletResponse response, String subject) {
        long retryAfter = attempts.retryAfterSeconds(ClientAddress.of(http), subject);
        if (retryAfter > 0) {
            response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many attempts. Try again in a few minutes.");
        }
    }
}
