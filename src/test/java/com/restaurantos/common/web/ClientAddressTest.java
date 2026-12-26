package com.restaurantos.common.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClientAddressTest {
    @Test
    void changingPortsDoNotCreateNewClients() {
        assertEquals("203.0.113.7", ClientAddress.normalize("203.0.113.7"));
        assertEquals("203.0.113.7", ClientAddress.normalize("203.0.113.7:50123"));
        assertEquals("203.0.113.7", ClientAddress.normalize("::ffff:203.0.113.7"));
        assertEquals(ClientAddress.normalize("[2001:db8:1:2::1]:443"), ClientAddress.normalize("[2001:db8:1:2::1]:555"));
    }

    @Test
    void groupsIpv6ByNetworkAndSeparatesOthers() {
        assertEquals(ClientAddress.normalize("2001:db8:1:2::1"), ClientAddress.normalize("2001:db8:1:2:ffff::9"));
        assertNotEquals(ClientAddress.normalize("2001:db8:1:2::1"), ClientAddress.normalize("2001:db8:1:3::1"));
        assertNotEquals(ClientAddress.normalize("203.0.113.7:1"), ClientAddress.normalize("203.0.113.8:1"));
    }

    @Test
    void toleratesMissingOrMalformedValues() {
        assertEquals("unknown", ClientAddress.normalize(null));
        assertEquals("unknown", ClientAddress.normalize(" "));
        assertEquals("host.invalid", ClientAddress.normalize("host.invalid"));
        assertEquals(":::::", ClientAddress.normalize(":::::"));
    }
}
