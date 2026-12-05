package com.restaurantos.modules.pickup;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PickupInputValidationTest {
    @Test
    void rejectsInvalidContactAndNestedQuantityBeforeCheckout() throws Exception {
        PickupService service = mock(PickupService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new PickupController(service, new PickupRequestLimiter(), null)).build();
        String checkout = "/api/v1/public/pickup/" + UUID.randomUUID() + "/checkout";
        String request = """
            {"items":[{"itemId":"%s","quantity":%s}],"guestName":"%s","guestPhone":"%s"}
            """;
        UUID item = UUID.randomUUID();
        for (String body : new String[] {
            request.formatted(item, 21, "Guest", "+919876543210"),
            request.formatted(item, 1, "Guest", "1234567"),
            request.formatted(item, 1, "Guest\\nSecond line", "+919876543210")
        }) {
            mvc.perform(post(checkout).contentType(MediaType.APPLICATION_JSON)
                .header("X-Pickup-Token", "synthetic").content(body)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }
}
