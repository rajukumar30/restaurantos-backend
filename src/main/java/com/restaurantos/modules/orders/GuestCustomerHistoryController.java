package com.restaurantos.modules.orders;

import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.common.web.ClientAddress;
import com.restaurantos.modules.orders.dto.GuestCustomerDto.*;
import com.restaurantos.modules.orders.service.GuestCustomerHistoryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping({"/api/v1/public/qr/{qrToken}/customer", "/api/v1/public/pickup/{branch}/customer"})
public class GuestCustomerHistoryController {
    private final GuestCustomerHistoryService service;
    private final GuestVerificationLimiter limit;

    GuestCustomerHistoryController(GuestCustomerHistoryService service, GuestVerificationLimiter limit) {
        this.service = service;
        this.limit = limit;
    }

    @GetMapping("/availability")
    public ResponseEntity<ApiResponse<Boolean>> availability() {
        return privateResponse("Phone verification availability", service.available());
    }

    @PostMapping("/otp/request")
    public ResponseEntity<ApiResponse<OtpRequested>> request(@PathVariable(required=false) String qrToken,
            @PathVariable(required=false) UUID branch, @Valid @RequestBody PhoneRequest body, HttpServletRequest request) {
        limit.check(ClientAddress.of(request));
        return privateResponse("Verification challenge requested", service.request(scope(qrToken, branch), body));
    }

    @PostMapping("/otp/verify")
    public ResponseEntity<ApiResponse<VerifiedSession>> verify(@PathVariable(required=false) String qrToken,
            @PathVariable(required=false) UUID branch, @Valid @RequestBody VerifyRequest body) {
        return privateResponse("Phone verified", service.verify(scope(qrToken, branch), body));
    }

    @GetMapping("/orders")
    public ResponseEntity<ApiResponse<List<CustomerOrder>>> orders(@PathVariable(required=false) String qrToken,
            @PathVariable(required=false) UUID branch, @RequestHeader(value="Authorization",required=false) String authorization) {
        return privateResponse("Verified customer history", service.orders(scope(qrToken, branch), authorization));
    }

    @DeleteMapping("/session")
    public ResponseEntity<Void> revoke(@PathVariable(required=false) String qrToken,
            @PathVariable(required=false) UUID branch, @RequestHeader(value="Authorization",required=false) String authorization) {
        service.revoke(scope(qrToken, branch), authorization);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private String scope(String qrToken, UUID branch) {
        if (branch != null) return "pickup:" + branch;
        if (qrToken == null || qrToken.startsWith("pickup:")) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return qrToken;
    }

    private <T> ResponseEntity<ApiResponse<T>> privateResponse(String message,T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(message,data));
    }
}
