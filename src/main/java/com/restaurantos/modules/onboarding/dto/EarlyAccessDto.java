package com.restaurantos.modules.onboarding.dto;
import com.restaurantos.common.validation.InputRules;
import jakarta.validation.constraints.*;
import java.util.*;
import java.time.Instant;
public final class EarlyAccessDto {
 private EarlyAccessDto(){}
 public record Plan(UUID id,String name,String description,long monthlyPricePaise,long annualPricePaise){}
 public record Catalogue(boolean acceptingApplications,List<Plan> plans){}
 public record Apply(@NotBlank @Size(max=150) @Pattern(regexp=InputRules.SINGLE_LINE,message="Control characters are not allowed") String restaurantName,@NotBlank @Size(max=150) @Pattern(regexp=InputRules.SINGLE_LINE,message="Control characters are not allowed") String ownerName,
  @NotBlank @Email @Size(max=255) String email,@NotBlank @Pattern(regexp=InputRules.INDIA_MOBILE,message="Enter a valid 10-digit Indian mobile number") String phone,
  @NotBlank @Size(max=100) @Pattern(regexp=InputRules.SINGLE_LINE,message="Control characters are not allowed") String city,@NotBlank @Pattern(regexp="CAFE|QSR|CASUAL|FAMILY|FINE|OTHER") String restaurantType,
  @Min(1) @Max(100) int branches,@NotNull UUID planId,@NotBlank @Pattern(regexp="MONTHLY|ANNUAL") String billingCycle){}
 public record Settings(boolean acceptingApplications,int maxActiveRestaurants){}
 public record SettingsUpdate(@NotNull Boolean acceptingApplications,@Min(1) @Max(50) int maxActiveRestaurants){}
 public record Application(UUID id,String restaurantName,String ownerName,String email,String phone,String city,String restaurantType,int branches,
  UUID planId,String planName,String billingCycle,long quotedPricePaise,String status,Instant createdAt,Instant inviteExpiresAt,UUID tenantId){}
 public record Invite(@Min(1) @Max(30) Integer trialDays){}
 public record Invitation(String token,Instant expiresAt){}
 public record Redeem(@NotBlank @Pattern(regexp="[0-9a-f]{64}") String token,@NotBlank @Size(min=12,max=72) String password,
  @NotBlank @Size(max=150) @Pattern(regexp=InputRules.SINGLE_LINE,message="Control characters are not allowed") String branchName,@AssertTrue boolean confirmRegistration){}
 public record InvitationProof(@NotBlank @Pattern(regexp="[0-9a-f]{64}") String token){}
 public record InvitationDetails(String restaurantName,String email,String planName,String billingCycle,long quotedPricePaise,Integer trialDays,Instant expiresAt){}
 public record Registered(UUID tenantId,UUID branchId,String subdomain){}
}
