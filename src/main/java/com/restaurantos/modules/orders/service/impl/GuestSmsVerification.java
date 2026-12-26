package com.restaurantos.modules.orders.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

@Component
class GuestSmsVerification {
    private final RestClient client;
    private final String serviceSid;
    private final boolean configured;

    GuestSmsVerification(@Value("${restaurantos.customer-auth.twilio-service-sid:}") String serviceSid,
                         @Value("${restaurantos.customer-auth.twilio-api-key:}") String apiKey,
                         @Value("${restaurantos.customer-auth.twilio-api-secret:}") String apiSecret) {
        this.serviceSid = serviceSid;
        configured = serviceSid.matches("VA[0-9a-fA-F]{32}") && apiKey.matches("SK[0-9a-fA-F]{32}") && !apiSecret.isBlank();
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = RestClient.builder().baseUrl("https://verify.twilio.com/v2")
                .requestFactory(factory).defaultHeaders(headers -> headers.setBasicAuth(apiKey, apiSecret)).build();
    }

    boolean configured() { return configured; }

    String start(String phone) {
        var body = new LinkedMultiValueMap<String, String>();
        body.add("To", phone);
        body.add("Channel", "sms");
        var response = send("Verifications", body);
        var sid = response.path("sid").asText();
        if (!sid.matches("VE[0-9a-fA-F]{32}") || !matches(response, phone) || !"pending".equals(response.path("status").asText()))
            throw unavailable();
        return sid;
    }

    boolean approved(String sid, String phone, String code) {
        var body = new LinkedMultiValueMap<String, String>();
        body.add("VerificationSid", sid);
        body.add("Code", code);
        try {
            var response = send("VerificationCheck", body);
            return sid.equals(response.path("sid").asText()) && matches(response, phone)
                    && "approved".equals(response.path("status").asText());
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == 404) return false;
            throw unavailable();
        }
    }

    private boolean matches(JsonNode response, String phone) {
        return serviceSid.equals(response.path("service_sid").asText()) && phone.equals(response.path("to").asText());
    }

    private JsonNode send(String path, LinkedMultiValueMap<String, String> body) {
        try {
            var response = client.post().uri("/Services/{sid}/{path}", serviceSid, path)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(body).retrieve().body(JsonNode.class);
            if (response == null) throw unavailable();
            return response;
        } catch (RestClientResponseException error) {
            if ("VerificationCheck".equals(path) && error.getStatusCode().value() == 404) throw error;
            throw unavailable();
        } catch (RestClientException error) {
            throw unavailable();
        }
    }

    private ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "SMS verification is temporarily unavailable.");
    }
}
