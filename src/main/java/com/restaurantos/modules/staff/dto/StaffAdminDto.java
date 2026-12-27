package com.restaurantos.modules.staff.dto;
import com.restaurantos.common.validation.InputRules;

import jakarta.validation.constraints.*;
import java.util.UUID;

public final class StaffAdminDto {
    private StaffAdminDto() {}
    public record InviteStaffRequest(
        @NotBlank @Size(max=150) @Pattern(regexp=InputRules.SINGLE_LINE,message="Control characters are not allowed") String name,
        @NotBlank @Email @Size(max=255) String email,
        @Pattern(regexp=InputRules.OPTIONAL_INDIA_MOBILE,message="Enter a valid Indian mobile number") String phone,
        @NotBlank @Size(min=12,max=100) String temporaryPassword,
        @NotNull UUID branchId,
        @NotBlank @Size(max=40) String roleKey) {}
    public record ResetStaffPassword(@NotNull UUID branchId, @NotBlank @Size(min=12,max=100) String temporaryPassword) {
        @Override public String toString() { return "ResetStaffPassword[REDACTED]"; }
    }
    public record StaffMember(UUID userId, String name, String email, String phone,
                              String accountStatus, String roles, String branches, boolean canRecordManualPayment) {}
    public record StaffCreated(UUID userId, UUID tenantUserId, UUID branchId,
                               String roleKey, String status) {}
    public record UpdateStaffRequest(@NotNull UUID branchId,
        @NotBlank @Size(max=150) @Pattern(regexp=InputRules.SINGLE_LINE,message="Control characters are not allowed") String name,@Pattern(regexp=InputRules.OPTIONAL_INDIA_MOBILE,message="Enter a valid Indian mobile number") String phone,
        @NotBlank @Size(max=40) String roleKey,@NotBlank @Pattern(regexp="ACTIVE|INACTIVE") String accountStatus,
        Boolean canRecordManualPayment) {}
}
