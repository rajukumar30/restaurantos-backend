package com.restaurantos.modules.analytics;
import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.analytics.dto.OwnerAnalyticsDto.Report;
import com.restaurantos.modules.analytics.service.OwnerAnalyticsService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.UUID;
@RestController
@RequestMapping("/api/v1/tenants/{tenant}/analytics")
public class OwnerAnalyticsController{
 private final OwnerAnalyticsService service;
 public OwnerAnalyticsController(OwnerAnalyticsService service){this.service=service;}
 @GetMapping public ApiResponse<Report> report(@PathVariable UUID tenant,@RequestParam UUID branchId,@RequestParam(required=false) Integer days,
 @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
 @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to,Authentication auth){
  return ApiResponse.success("Analytics loaded",service.report(tenant,branchId,days,from,to,auth));
 }
}
