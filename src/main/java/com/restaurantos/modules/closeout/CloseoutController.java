package com.restaurantos.modules.closeout;

import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.closeout.CloseoutDto.*;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tenants/{tenant}/branches/{branch}/closeout")
public class CloseoutController {
    private final CloseoutService service;

    CloseoutController(CloseoutService service) {
        this.service = service;
    }

    @GetMapping
    ResponseEntity<ApiResponse<Report>> report(@PathVariable UUID tenant, @PathVariable UUID branch,
            @RequestParam Instant from, @RequestParam Instant to, @RequestParam(defaultValue = "0") int paymentPage,
            @RequestParam(defaultValue = "0") int refundPage, Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success("Branch closeout",
                service.report(tenant, branch, from, to, paymentPage, refundPage, auth)));
    }

    @PostMapping("/refunds")
    ApiResponse<Refund> request(@PathVariable UUID tenant, @PathVariable UUID branch,
                                @Valid @RequestBody RequestRefund request, Authentication auth) {
        return ApiResponse.success("Refund request recorded", service.request(tenant, branch, request, auth));
    }

    @PatchMapping("/refunds/{id}")
    ApiResponse<Refund> update(@PathVariable UUID tenant, @PathVariable UUID branch, @PathVariable UUID id,
                               @Valid @RequestBody UpdateRefund request, Authentication auth) {
        return ApiResponse.success("Refund status saved", service.update(tenant, branch, id, request, auth));
    }

    @PostMapping("/observations")
    ApiResponse<Void> record(@PathVariable UUID tenant, @PathVariable UUID branch,
                             @Valid @RequestBody RecordObservation request, Authentication auth) {
        service.record(tenant, branch, request, auth);
        return ApiResponse.success("Shift comparison saved", null);
    }
}
