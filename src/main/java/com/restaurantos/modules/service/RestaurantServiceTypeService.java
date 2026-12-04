package com.restaurantos.modules.service;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class RestaurantServiceTypeService {
    private final RestaurantServiceTypeDao dao;
    public RestaurantServiceTypeService(RestaurantServiceTypeDao dao) { this.dao = dao; }

    public RestaurantServiceType current(UUID tenant) { return requireRestaurant(tenant, false); }

    @Transactional
    public RestaurantServiceType change(UUID tenant, RestaurantServiceType requested) {
        var current = requireRestaurant(tenant, true);
        if (requested == current) return current;
        if (current == RestaurantServiceType.TABLE_SERVICE && dao.hasActiveTables(tenant)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Finish active table orders and settle open bills before changing service type.");
        }
        if (current == RestaurantServiceType.SELF_SERVICE_DINE_IN && dao.hasUnfinishedSelfService(tenant)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Finish self-service orders and resolve outstanding payments before changing service type.");
        }
        dao.update(tenant, requested);
        return requested;
    }

    private RestaurantServiceType requireRestaurant(UUID tenant, boolean lock) {
        var type = dao.current(tenant, lock);
        if (type == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Restaurant not found.");
        return type;
    }
}
