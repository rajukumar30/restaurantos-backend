package com.restaurantos.modules.auth;

import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.common.web.ClientAddress;
import com.restaurantos.modules.auth.dto.LoginResponse;
import com.restaurantos.modules.auth.dto.LoginRequest;
import com.restaurantos.modules.auth.service.AuthService;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/workspace")
public class WorkspaceIdentityController {
    private final WorkspaceIdentityService service;
    private final AuthService auth;
    private final LoginAttemptLimiter attempts;
    public WorkspaceIdentityController(WorkspaceIdentityService service, AuthService auth, LoginAttemptLimiter attempts) {
        this.service = service;
        this.auth = auth;
        this.attempts = attempts;
    }

    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request,
            @RequestHeader(HttpHeaders.ORIGIN) String origin, HttpServletRequest http, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        service.requireIdentityOrigin(origin);
        long retryAfter = attempts.retryAfterSeconds(ClientAddress.of(http), request.email());
        if (retryAfter > 0) {
            response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many sign-in attempts. Try again shortly.");
        }
        return ApiResponse.success("Identity authenticated", auth.loginIdentity(request));
    }

    public record Issue(UUID tenantId,
            @NotBlank @Pattern(regexp = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?") String label,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String challenge) {}

    public record Exchange(UUID tenantId,
            @NotBlank @Pattern(regexp = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?") String label,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String code,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String verifier) {
        @Override public String toString() { return "Exchange[REDACTED]"; }
    }

    @PostMapping("/issue")
    public ApiResponse<WorkspaceTransferService.Issued> issue(@Valid @RequestBody Issue request,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestHeader(HttpHeaders.ORIGIN) String origin, Authentication authentication, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return ApiResponse.success("Workspace transfer issued",
            service.issue(authentication, authorization, origin, request.tenantId(), request.label(), request.challenge()));
    }

    @PostMapping("/exchange")
    public ApiResponse<LoginResponse> exchange(@Valid @RequestBody Exchange request,
            @RequestHeader(HttpHeaders.ORIGIN) String origin, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return ApiResponse.success("Workspace authenticated",
            service.exchange(request.code(), request.verifier(), origin, request.tenantId(), request.label()));
    }
}
