package com.restaurantos.modules.pickup;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
public class PickupGateway {
    public record Merchant(String keyId, String keySecret, String webhookSecret) {}

    private final Map<UUID, Merchant> merchants;
    private final RestClient client;

    public PickupGateway(ObjectMapper json, @Value("${orvilo.pickup.merchants:}") String configuration)
            throws java.io.IOException {
        merchants = configuration.isBlank() ? Map.of() : Map.copyOf(json.readValue(configuration, new TypeReference<Map<UUID, Merchant>>() {}));
        merchants.values().forEach(merchant -> {
            if (merchant.keyId() == null || !merchant.keyId().matches("rzp_(test|live)_[A-Za-z0-9]+")
                    || merchant.keySecret() == null || merchant.keySecret().isBlank()
                    || merchant.webhookSecret() == null || merchant.webhookSecret().isBlank()) {
                throw new IllegalArgumentException("Invalid pickup merchant configuration");
            }
        });
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(6));
        client = RestClient.builder().baseUrl("https://api.razorpay.com/v1")
                .requestFactory(factory).build();
    }

    Merchant merchant(UUID branch) { return merchants.get(branch); }

    String createOrder(Merchant merchant, UUID orderId, long amount, String currency) {
        try {
            var response = client.post().uri("/orders")
                    .headers(headers -> headers.setBasicAuth(merchant.keyId(), merchant.keySecret()))
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .body(Map.of("amount", amount, "currency", currency, "receipt", orderId.toString(),
                            "partial_payment", false))
                    .retrieve().body(JsonNode.class);
            return requireMatchingOrder(response, orderId, amount, currency);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment checkout is unavailable.");
        }
    }

    String findOrder(Merchant merchant, UUID orderId, long amount, String currency) {
        try {
            var response = client.get().uri(builder -> builder.path("/orders")
                    .queryParam("receipt", orderId.toString()).queryParam("count", 2).build())
                    .headers(headers -> headers.setBasicAuth(merchant.keyId(), merchant.keySecret()))
                    .retrieve().body(JsonNode.class);
            JsonNode items = response == null ? null : response.path("items");
            if (items == null || !items.isArray() || items.size() > 1) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not recover payment checkout.");
            }
            return items.isEmpty() ? null : requireMatchingOrder(items.get(0), orderId, amount, currency);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not recover payment checkout.");
        }
    }

    private static String requireMatchingOrder(JsonNode response, UUID receipt, long amount, String currency) {
        if (response == null || response.path("amount").asLong(-1) != amount
                || !currency.equals(response.path("currency").asText())
                || !receipt.toString().equals(response.path("receipt").asText())
                || !response.path("id").asText().matches("order_[A-Za-z0-9]+")) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment checkout is unavailable.");
        }
        return response.path("id").asText();
    }

    JsonNode payment(Merchant merchant, String paymentId) {
        try {
            return client.get().uri("/payments/{paymentId}", paymentId)
                    .headers(headers -> headers.setBasicAuth(merchant.keyId(), merchant.keySecret()))
                    .retrieve().body(JsonNode.class);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not verify payment yet.");
        }
    }

    JsonNode orderPayments(Merchant merchant, String orderId) {
        try {
            var response = client.get().uri("/orders/{orderId}/payments", orderId)
                    .headers(headers -> headers.setBasicAuth(merchant.keyId(), merchant.keySecret()))
                    .retrieve().body(JsonNode.class);
            if (response == null || !response.path("items").isArray()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not verify payment yet.");
            }
            return response.path("items");
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not verify payment yet.");
        }
    }

    boolean validWebhook(Merchant merchant, byte[] body, String signature) {
        if (signature == null || !signature.matches("[0-9a-fA-F]{64}")) return false;
        try {
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(new SecretKeySpec(merchant.webhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return MessageDigest.isEqual(hmac.doFinal(body), HexFormat.of().parseHex(signature));
        } catch (java.security.GeneralSecurityException exception) {
            throw new IllegalStateException("Webhook verification unavailable", exception);
        }
    }
}
