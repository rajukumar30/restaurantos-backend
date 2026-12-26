package com.restaurantos.modules.pickup;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PickupGatewayTest {
    @Test void verifiesTheOriginalWebhookBytesOnly() throws Exception {
        var gateway = new PickupGateway(new ObjectMapper(), "");
        var merchant = new PickupGateway.Merchant("rzp_test_fixture", "unused", "fixture-webhook-secret");
        byte[] original = "{\"event\":\"payment.captured\"}".getBytes(StandardCharsets.UTF_8);
        var hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(merchant.webhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = HexFormat.of().formatHex(hmac.doFinal(original));

        assertTrue(gateway.validWebhook(merchant, original, signature));
        assertFalse(gateway.validWebhook(merchant, "{\"event\": \"payment.captured\"}".getBytes(StandardCharsets.UTF_8), signature));
        assertFalse(gateway.validWebhook(merchant, original, ""));
    }
}
