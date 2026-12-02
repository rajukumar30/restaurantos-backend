package com.restaurantos.modules.platform.dto;
import com.restaurantos.common.validation.InputRules;
import com.restaurantos.modules.service.RestaurantServiceType;

import jakarta.validation.constraints.*;
import java.util.UUID;

/** Existing onboarding request and response JSON contract. */
public final class RestaurantOnboardingDto {
    private RestaurantOnboardingDto() {}
    public record CreateRestaurantRequest(
        @NotBlank @Size(max=150) @Pattern(regexp=InputRules.SINGLE_LINE,message="Control characters are not allowed") String restaurantName,
        @NotBlank @Size(max=150) @Pattern(regexp=InputRules.SINGLE_LINE,message="Control characters are not allowed") String branchName,
        @NotBlank @Size(max=150) @Pattern(regexp=InputRules.SINGLE_LINE,message="Control characters are not allowed") String ownerName,
        @NotBlank @Email @Size(max=255) String ownerEmail,
        @NotBlank @Size(min=12,max=100) String ownerPassword,
        @Pattern(regexp=InputRules.OPTIONAL_INDIA_MOBILE,message="Enter a valid Indian mobile number") String ownerPhone,
        @Pattern(regexp=InputRules.OPTIONAL_INDIA_CONTACT,message="Enter a valid Indian contact number") String branchPhone,
        @Size(max=4000) String addressJson,
        RestaurantServiceType serviceType) {
        public CreateRestaurantRequest(String restaurantName, String branchName, String ownerName, String ownerEmail,
                                       String ownerPassword, String ownerPhone, String branchPhone, String addressJson) {
            this(restaurantName, branchName, ownerName, ownerEmail, ownerPassword, ownerPhone, branchPhone, addressJson, null);
        }
    }
    public record RestaurantCreated(UUID tenantId, UUID branchId, UUID ownerUserId,
                                    String slug, String subdomain, String restaurantUrl, String status) {}
}
