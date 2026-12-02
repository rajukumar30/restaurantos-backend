package com.restaurantos.modules.service;

import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.modules.auth.repository.AuthDao;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class RestaurantServiceTypeController {
    public record Selection(@NotNull RestaurantServiceType serviceType) {}
    private final RestaurantServiceTypeService service;
    private final AuthDao auth;

    public RestaurantServiceTypeController(RestaurantServiceTypeService service, AuthDao auth) {
        this.service = service;
        this.auth = auth;
    }

    @GetMapping("/platform/restaurants/{tenant}/service-type")
    ApiResponse<Selection> platformSelection(@PathVariable UUID tenant) {
        return ApiResponse.success("Restaurant service type", new Selection(service.current(tenant)));
    }

    @PutMapping("/platform/restaurants/{tenant}/service-type")
    ApiResponse<Selection> change(@PathVariable UUID tenant, @Valid @RequestBody Selection selection) {
        return ApiResponse.success("Service type updated", new Selection(service.change(tenant, selection.serviceType())));
    }

    @GetMapping("/tenants/{tenant}/service-type")
    ApiResponse<Selection> restaurantSelection(@PathVariable UUID tenant, Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID actor)
                || auth.roleKeys(actor, tenant).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Restaurant membership required.");
        }
        return platformSelection(tenant);
    }
}
