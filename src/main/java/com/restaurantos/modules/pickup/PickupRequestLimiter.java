package com.restaurantos.modules.pickup;

import java.util.HashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class PickupRequestLimiter {
    private long minute = Long.MIN_VALUE;
    private final Map<String, Integer> attempts = new HashMap<>();

    synchronized void check(String peer) {
        long current = System.nanoTime() / 60_000_000_000L;
        if (minute != current) {
            attempts.clear();
            minute = current;
        }
        int count = attempts.getOrDefault(peer, 0);
        if (count >= 120 || (count == 0 && attempts.size() >= 4096)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Checkout is busy. Try again shortly.");
        }
        attempts.put(peer, count + 1);
    }
}
