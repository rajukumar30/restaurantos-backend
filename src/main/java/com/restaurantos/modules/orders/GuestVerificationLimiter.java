package com.restaurantos.modules.orders;

import java.util.HashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Limits SMS sends across phone numbers, without trusting forwarded headers. */
@Component
class GuestVerificationLimiter {
    private final Map<String, Integer> sends = new HashMap<>();
    private long minute = Long.MIN_VALUE;

    synchronized void check(String peer) {
        long now = System.nanoTime() / 60_000_000_000L;
        if (now != minute) {
            sends.clear();
            minute = now;
        }
        int count = sends.getOrDefault(peer, 0);
        if (count >= 10 || (count == 0 && sends.size() >= 4096))
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many verification requests. Try again shortly.");
        sends.put(peer, count + 1);
    }
}
