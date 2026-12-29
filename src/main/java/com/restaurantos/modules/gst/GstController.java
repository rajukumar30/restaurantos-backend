package com.restaurantos.modules.gst;

import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.gst.GstDto.*;
import jakarta.validation.Valid;
import java.time.YearMonth;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tenants/{tenant}/gst")
public class GstController {
    private final GstService service;
    public GstController(GstService service) { this.service = service; }

    @GetMapping("/settings")
    public ApiResponse<Settings> settings(@PathVariable UUID tenant, @RequestParam UUID branchId, Authentication auth) {
        return ApiResponse.success("GST settings", service.settings(tenant, branchId, auth));
    }

    @PutMapping("/settings")
    public ApiResponse<Settings> update(@PathVariable UUID tenant, @RequestParam UUID branchId,
                                        @Valid @RequestBody Update request, Authentication auth) {
        return ApiResponse.success("GST settings saved", service.update(tenant, branchId, request, auth));
    }

    @GetMapping("/invoices")
    public ResponseEntity<ApiResponse<Register>> invoices(@PathVariable UUID tenant, @RequestParam UUID branchId,
                                                          @RequestParam YearMonth month, Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success("GST invoices", service.register(tenant, branchId, month, auth)));
    }
}
