package com.restaurantos.modules.platform;
import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.platform.dto.PlatformAuditDto.*;
import com.restaurantos.modules.platform.service.PlatformAuditService;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import java.util.*;
@RestController
@RequestMapping("/api/v1/platform/audit")
public class PlatformAuditController {
 private final PlatformAuditService service;
 public PlatformAuditController(PlatformAuditService service){this.service=service;}
 @GetMapping
 public ResponseEntity<ApiResponse<List<AuditEvent>>> list(
     @RequestParam(defaultValue="0") int page, @RequestParam(required=false) UUID tenantId) {
  return ResponseEntity.ok().cacheControl(CacheControl.noStore())
      .body(ApiResponse.success("Platform audit events",service.list(page,tenantId)));
 }
}
