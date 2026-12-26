package com.restaurantos.common.web;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Rate-limit key for the calling network.
 *
 * <p>Tomcat resolves the address from X-Forwarded-For only when the direct peer is a private
 * proxy address (server.forward-headers-strategy=native), so callers never read that header themselves.
 * Azure App Service appends the caller's ephemeral port, which must not create a new key per connection.
 */
public final class ClientAddress {
    private static final int IPV6_NETWORK_BYTES = 8;

    private ClientAddress() {}

    public static String of(HttpServletRequest request) {
        return normalize(request.getRemoteAddr());
    }

    static String normalize(String remote) {
        if (remote == null || remote.isBlank()) return "unknown";
        String address = remote.trim();
        if (address.startsWith("[")) {
            int end = address.indexOf(']');
            if (end > 0) address = address.substring(1, end);
        } else if (address.indexOf('.') > 0 && address.indexOf(':') == address.lastIndexOf(':')
                && address.indexOf(':') > 0) {
            address = address.substring(0, address.indexOf(':'));
        }
        // Only literals reach InetAddress, so this can never trigger a DNS lookup.
        if (address.indexOf(':') < 0 || !address.matches("[0-9a-fA-F:.%]+")) return address;
        int zone = address.indexOf('%');
        if (zone >= 0) address = address.substring(0, zone);
        try {
            byte[] bytes = InetAddress.getByName(address).getAddress();
            // IPv4-mapped addresses come back as four bytes; one IPv6 subscriber normally controls a /64.
            return bytes.length == 4 ? InetAddress.getByAddress(bytes).getHostAddress()
                : HexFormat.of().formatHex(Arrays.copyOf(bytes, IPV6_NETWORK_BYTES)) + "::/64";
        } catch (UnknownHostException invalid) {
            return address;
        }
    }
}
