package com.restaurantos.modules.pickup;

import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.common.web.ClientAddress;
import com.restaurantos.modules.orders.service.GuestCustomerHistoryService;
import com.restaurantos.modules.pickup.PickupDto.*;
import com.restaurantos.modules.tables.dto.PublicRestaurantDto.RestaurantMenu;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class PickupController {
    private final PickupService service;
    private final PickupRequestLimiter limit;
    private final GuestCustomerHistoryService history;
    PickupController(PickupService service, PickupRequestLimiter limit, GuestCustomerHistoryService history) {
        this.service = service;
        this.limit = limit;
        this.history = history;
    }

    @GetMapping("/public/pickup/{branch}/menu")
    ApiResponse<RestaurantMenu> menu(@PathVariable UUID branch) {
        return ApiResponse.success("Pickup menu", service.menu(branch));
    }

    @PostMapping("/public/pickup/{branch}/quote")
    ResponseEntity<ApiResponse<Quote>> quote(@PathVariable UUID branch, @Valid @RequestBody CheckoutRequest request,
            HttpServletRequest http, @RequestHeader(value="Authorization",required=false) String authorization) {
        limit.check(ClientAddress.of(http));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success("Pickup quote",
                service.quote(branch, request, account(branch, request.guestPhone(), authorization))));
    }

    @PostMapping("/public/pickup/{branch}/checkout")
    ApiResponse<Checkout> checkout(@PathVariable UUID branch, @RequestHeader("X-Pickup-Token") String token,
                                   @Valid @RequestBody CheckoutRequest request, HttpServletRequest http,
                                   @RequestHeader(value="Authorization",required=false) String authorization) {
        limit.check(ClientAddress.of(http));
        return ApiResponse.success("Pickup checkout",
                service.checkout(branch, token, request, account(branch, request.guestPhone(), authorization)));
    }

    private UUID account(UUID branch, String phone, String authorization) {
        UUID account = authorization == null ? null : history.accountForPickup(branch, phone, authorization);
        if (authorization != null && account == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Verify the checkout phone number again.");
        }
        return account;
    }

    @PostMapping("/public/pickup/{branch}/verify")
    ResponseEntity<ApiResponse<Order>> verify(@PathVariable UUID branch, @RequestHeader("X-Pickup-Token") String token,
                              @RequestParam(required = false) String paymentId, HttpServletRequest http) {
        limit.check(ClientAddress.of(http));
        return privateOrder("Pickup payment status", service.verify(branch, token, paymentId));
    }

    @GetMapping("/public/pickup/{branch}/tracking")
    ResponseEntity<ApiResponse<Order>> tracking(@PathVariable UUID branch, @RequestHeader("X-Pickup-Token") String token) {
        return privateOrder("Pickup details", service.track(branch, token));
    }

    private ResponseEntity<ApiResponse<Order>> privateOrder(String message, Order order) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(message, order));
    }

    @GetMapping("/public/pickup/{branch}/board")
    ApiResponse<List<String>> board(@PathVariable UUID branch) {
        return ApiResponse.success("Ready pickup numbers", service.board(branch));
    }

    @PostMapping("/public/pickup/{branch}/webhook")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void webhook(@PathVariable UUID branch, @RequestBody byte[] body,
                 @RequestHeader("X-Razorpay-Signature") String signature) {
        service.webhook(branch, body, signature);
    }

    @GetMapping("/tenants/{tenant}/branches/{branch}/pickup/settings")
    ApiResponse<Settings> settings(@PathVariable UUID tenant, @PathVariable UUID branch, Authentication auth) {
        return ApiResponse.success("Pickup settings", service.settings(tenant, branch, auth));
    }

    @PutMapping("/tenants/{tenant}/branches/{branch}/pickup/settings")
    ApiResponse<Settings> configure(@PathVariable UUID tenant, @PathVariable UUID branch,
                                    @RequestParam boolean enabled, Authentication auth) {
        return ApiResponse.success("Pickup settings", service.configure(tenant, branch, enabled, auth));
    }

    @GetMapping("/tenants/{tenant}/branches/{branch}/pickup/queue")
    ApiResponse<List<Order>> queue(@PathVariable UUID tenant, @PathVariable UUID branch,
                                   @RequestParam(required = false) String pickupNumber, Authentication auth) {
        return ApiResponse.success("Pickup queue", service.queue(tenant, branch, pickupNumber, auth));
    }

    @GetMapping("/tenants/{tenant}/branches/{branch}/pickup/orders")
    ApiResponse<List<Order>> orders(@PathVariable UUID tenant, @PathVariable UUID branch,
                                    @RequestParam(defaultValue = "false") boolean collected, Authentication auth) {
        return ApiResponse.success("Pickup orders", service.orders(tenant, branch, collected, auth));
    }

    @GetMapping("/tenants/{tenant}/branches/{branch}/pickup/payment-review")
    ApiResponse<List<PaymentReview>> paymentReview(@PathVariable UUID tenant, @PathVariable UUID branch,
                                                   Authentication auth) {
        return ApiResponse.success("Pickup payment review", service.paymentReview(tenant, branch, auth));
    }

    @PatchMapping("/tenants/{tenant}/branches/{branch}/pickup/items/{item}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void advance(@PathVariable UUID tenant, @PathVariable UUID branch, @PathVariable UUID item,
                 @RequestParam String status, Authentication auth) {
        service.advance(tenant, branch, item, status, auth);
    }
}
