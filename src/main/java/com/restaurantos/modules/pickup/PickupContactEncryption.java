package com.restaurantos.modules.pickup;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.restaurantos.modules.pickup.PickupDto.Contact;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
class PickupContactEncryption {
    private static final String VERSION = "v1";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private final ObjectMapper json;
    private final String writeKey;
    private final Map<String, SecretKey> keys;
    private final SecureRandom random = new SecureRandom();

    PickupContactEncryption(ObjectMapper json, @Value("${orvilo.pickup.contact-keys:}") String configuration,
                            @Value("${orvilo.pickup.contact-write-key:}") String writeKey) {
        this.json = json;
        this.writeKey = writeKey;
        var loaded = new HashMap<String, SecretKey>();
        try {
            if (!configuration.isBlank()) {
                Map<String, String> entries = json.readValue(configuration, new TypeReference<>() {});
                for (var entry : entries.entrySet()) {
                    byte[] key = Base64.getDecoder().decode(entry.getValue());
                    if (!entry.getKey().matches("[A-Za-z0-9_-]{1,40}") || key.length != 32)
                        throw new IllegalArgumentException();
                    var secret = new SecretKeySpec(key, "AES");
                    if (loaded.containsValue(secret)) throw new IllegalArgumentException();
                    loaded.put(entry.getKey(), secret);
                }
            }
            if (!writeKey.isEmpty() && !loaded.containsKey(writeKey)) throw new IllegalArgumentException();
        } catch (IOException | RuntimeException ignored) {
            throw new IllegalStateException("Invalid pickup contact key configuration");
        }
        keys = Map.copyOf(loaded);
    }

    boolean writesEncrypted() {
        return !writeKey.isEmpty();
    }

    void requireRotationSource(String sourceKey) {
        if (!writesEncrypted() || writeKey.equals(sourceKey) || !keys.containsKey(sourceKey)) {
            throw new IllegalStateException("Pickup contact rotation requires distinct configured source and write keys");
        }
    }

    String encrypt(UUID tenant, UUID branch, UUID order, Contact contact) {
        SecretKey key = keys.get(writeKey);
        if (key == null) throw new IllegalStateException("Pickup contact write key is unavailable");
        var nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, key, nonce, writeKey, tenant, branch, order)
                    .doFinal(json.writeValueAsBytes(contact));
            byte[] payload = ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
            return VERSION + ":" + writeKey + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(payload);
        } catch (GeneralSecurityException | IOException ignored) {
            throw new IllegalStateException("Could not encrypt pickup contact");
        }
    }

    Contact decrypt(UUID tenant, UUID branch, UUID order, String stored) {
        try {
            String[] parts = stored.split(":", -1);
            if (parts.length != 3 || !VERSION.equals(parts[0])) throw new IllegalArgumentException();
            SecretKey key = keys.get(parts[1]);
            if (key == null) throw new IllegalArgumentException();
            byte[] payload = Base64.getUrlDecoder().decode(parts[2]);
            if (payload.length <= NONCE_BYTES + TAG_BITS / 8) throw new IllegalArgumentException();
            byte[] nonce = java.util.Arrays.copyOf(payload, NONCE_BYTES);
            var plaintext = cipher(Cipher.DECRYPT_MODE, key, nonce, parts[1], tenant, branch, order)
                    .doFinal(payload, NONCE_BYTES, payload.length - NONCE_BYTES);
            return json.readValue(plaintext, Contact.class);
        } catch (GeneralSecurityException | IOException | IllegalArgumentException ignored) {
            throw new IllegalStateException("Could not decrypt pickup contact");
        }
    }

    private static Cipher cipher(int mode, SecretKey key, byte[] nonce, String keyId,
                                 UUID tenant, UUID branch, UUID order) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        String context = "pickup-contact:" + VERSION + ":" + keyId + ":" + tenant + ":" + branch + ":" + order;
        cipher.updateAAD(context.getBytes(StandardCharsets.US_ASCII));
        return cipher;
    }
}
