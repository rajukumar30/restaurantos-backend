package com.restaurantos.modules.platform;

import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.auth.dto.PasswordDto.ResetLink;
import com.restaurantos.modules.auth.service.PasswordService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/** Lets a platform administrator help an owner who cannot sign in, without learning their password. */
@RestController
@RequestMapping("/api/v1/platform/restaurants/{tenantId}/owners/{ownerId}/password-reset")
public class PlatformOwnerRecoveryController {
    private final PasswordService service;

    public PlatformOwnerRecoveryController(PasswordService service) { this.service = service; }

    @PostMapping
    public ApiResponse<ResetLink> issue(@PathVariable UUID tenantId, @PathVariable UUID ownerId,
                                        Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID actor))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        return ApiResponse.success("Reset link created", service.issueOwnerLink(tenantId, ownerId, actor));
    }
}
