package com.restaurantos.modules.auth;

import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.common.web.ClientAddress;
import com.restaurantos.modules.auth.dto.LoginRequest;
import com.restaurantos.modules.auth.dto.LoginResponse;
import com.restaurantos.modules.auth.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/mobile")
public class MobileIdentityController {
    private final AuthService auth;
    private final JwtService jwt;
    private final WorkspaceIdentityService workspaces;
    private final LoginAttemptLimiter attempts;
    private final boolean enabled;
    private final MobileRefreshService refresh;
    public MobileIdentityController(AuthService auth, JwtService jwt, WorkspaceIdentityService workspaces,
            LoginAttemptLimiter attempts, MobileRefreshService refresh,
            @Value("${restaurantos.mobile.identity.enabled:false}") boolean enabled,
            @Value("${restaurantos.identity.enabled:false}") boolean identityEnabled) {
        this.auth = auth; this.jwt = jwt; this.workspaces = workspaces; this.attempts = attempts; this.refresh = refresh;
        this.enabled = enabled && identityEnabled;
    }
    private void requireEnabled(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (!enabled) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Mobile identity unavailable");
    }
    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http, HttpServletResponse response) {
        requireEnabled(response);
        long retryAfter = attempts.retryAfterSeconds(ClientAddress.of(http), request.email());
        if (retryAfter > 0) {
            response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many sign-in attempts");
        }
        var account = auth.loginIdentity(request);
        if (account.authorities().contains("PLATFORM_ADMIN") || account.memberships().isEmpty())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Restaurant account required");
        return ApiResponse.success("Mobile identity authenticated",
            new LoginResponse(jwt.issueMobileIdentity(account.userId(), account.email()), "Bearer",
                account.userId(), account.name(), account.email(), List.of("TENANT_USER"), account.memberships()));
    }
    public record Select(@NotNull UUID tenantId,
        @NotBlank @Pattern(regexp="[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?") String label, boolean persistent) {}
    @PostMapping("/select")
    public ApiResponse<?> select(@Valid @RequestBody Select request,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            Authentication authentication, HttpServletResponse response) {
        requireEnabled(response);
        var selected = workspaces.selectMobile(authentication, authorization, request.tenantId(), request.label());
        if (!request.persistent()) return ApiResponse.success("Mobile workspace authenticated", selected);
        return ApiResponse.success("Mobile workspace authenticated",
            refresh.create(selected, ((JwtService.Session) authentication.getDetails()).id()));
    }
    public record Refresh(@NotBlank @Pattern(regexp="[A-Za-z0-9_-]{43}") String refreshToken,
        @NotBlank @Pattern(regexp="[a-f0-9]{32}") String requestId) { @Override public String toString(){return "Refresh[credentials=REDACTED]";} }
    public record Revoke(@NotBlank @Pattern(regexp="[A-Za-z0-9_-]{43}") String refreshToken) { @Override public String toString(){return "Revoke[credentials=REDACTED]";} }
    @PostMapping("/refresh")
    public ApiResponse<MobileRefreshService.MobileSession> refresh(@Valid @RequestBody Refresh request, HttpServletResponse response) {
        requireEnabled(response);
        return ApiResponse.success("Mobile session renewed", refresh.renew(request.refreshToken(), request.requestId()));
    }
    @PostMapping("/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@Valid @RequestBody Revoke request, HttpServletResponse response) {
        requireEnabled(response);
        refresh.revoke(request.refreshToken());
    }
}
