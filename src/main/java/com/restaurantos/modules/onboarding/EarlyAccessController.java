package com.restaurantos.modules.onboarding;
import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.onboarding.dto.EarlyAccessDto.*;
import com.restaurantos.modules.onboarding.service.EarlyAccessService;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController
public class EarlyAccessController{
 private final EarlyAccessService service;
 public EarlyAccessController(EarlyAccessService service){this.service=service;}
 @GetMapping("/api/v1/public/onboarding/plans") public ApiResponse<Catalogue> plans(){return ApiResponse.success("Early access plans",service.catalogue());}
 @PostMapping("/api/v1/public/onboarding/applications") public ApiResponse<Void> apply(@Valid @RequestBody Apply request){service.apply(request);return ApiResponse.success("If eligible, your application has been received.",null);}
 @PostMapping("/api/v1/public/onboarding/invitation") public ApiResponse<InvitationDetails> details(@Valid @RequestBody InvitationProof request){return ApiResponse.success("Invitation details",service.details(request));}
 @PostMapping("/api/v1/public/onboarding/register") public ApiResponse<Registered> register(@Valid @RequestBody Redeem request){return ApiResponse.success("Restaurant created",service.register(request));}
 @GetMapping("/api/v1/platform/onboarding/applications") public ApiResponse<List<Application>> list(@RequestParam(defaultValue="0") int page){return ApiResponse.success("Applications",service.list(page));}
 @GetMapping("/api/v1/platform/onboarding/settings") public ApiResponse<Settings> settings(){return ApiResponse.success("Settings",service.settings());}
 @PutMapping("/api/v1/platform/onboarding/settings") public ApiResponse<Settings> update(@Valid @RequestBody SettingsUpdate request){return ApiResponse.success("Settings updated",service.update(request));}
 @PostMapping("/api/v1/platform/onboarding/applications/{id}/invite") public ApiResponse<Invitation> invite(@PathVariable UUID id,@Valid @RequestBody Invite request,Authentication auth){return ApiResponse.success("Invitation created",service.invite(id,request,auth));}
 @PostMapping("/api/v1/platform/onboarding/applications/{id}/reject") public ApiResponse<Void> reject(@PathVariable UUID id){service.reject(id);return ApiResponse.success("Application rejected",null);}
}
