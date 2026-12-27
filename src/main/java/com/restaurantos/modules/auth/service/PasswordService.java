package com.restaurantos.modules.auth.service;

import com.restaurantos.modules.auth.dto.PasswordDto.ResetLink;

import java.util.UUID;

/** Every successful replacement ends all of the person's existing sign-ins. */
public interface PasswordService {
    void change(UUID userId, String currentPassword, String newPassword);

    /** Behaves identically whether or not the account exists. */
    void requestEmailReset(String email);

    void redeem(String token, String newPassword);

    /** The caller must already have authorized access to this account. */
    void assign(UUID userId, String newPassword);

    ResetLink issueOwnerLink(UUID tenantId, UUID ownerId, UUID actor);
}
