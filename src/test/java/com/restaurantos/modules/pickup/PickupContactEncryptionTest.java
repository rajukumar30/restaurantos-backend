package com.restaurantos.modules.pickup;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurantos.modules.pickup.PickupDto.Contact;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PickupContactEncryptionTest {
    private final String keys = "{\"test\":\"" + Base64.getEncoder().encodeToString(new byte[32]) + "\"}";
    private final ObjectMapper json = new ObjectMapper();
    private final PickupContactEncryption encryption = new PickupContactEncryption(json, keys, "test");

    @Test
    void bindsCiphertextToTenantBranchAndOrder() {
        UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), order = UUID.randomUUID();
        var contact = new Contact("Synthetic guest", "+919876543210");
        String encrypted = encryption.encrypt(tenant, branch, order, contact);
        assertNotEquals(encrypted, encryption.encrypt(tenant, branch, order, contact));
        assertEquals(contact, encryption.decrypt(tenant, branch, order, encrypted));
        assertThrows(IllegalStateException.class, () -> encryption.decrypt(UUID.randomUUID(), branch, order, encrypted));
        assertThrows(IllegalStateException.class, () -> encryption.decrypt(tenant, UUID.randomUUID(), order, encrypted));
        assertThrows(IllegalStateException.class, () -> encryption.decrypt(tenant, branch, UUID.randomUUID(), encrypted));
        assertThrows(IllegalStateException.class, () -> encryption.decrypt(tenant, branch, order,
                encrypted.replace("v1:", "v9:")));
        String[] parts = encrypted.split(":");
        byte[] payload = Base64.getUrlDecoder().decode(parts[2]);
        payload[payload.length - 1] ^= 1;
        String altered = parts[0] + ":" + parts[1] + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(payload);
        assertThrows(IllegalStateException.class, () -> encryption.decrypt(tenant, branch, order, altered));
        assertThrows(IllegalStateException.class, () ->
                new PickupContactEncryption(json, "", "").decrypt(tenant, branch, order, encrypted));
        assertEquals(contact, new PickupContactEncryption(json, keys, "").decrypt(tenant, branch, order, encrypted));
    }
}
