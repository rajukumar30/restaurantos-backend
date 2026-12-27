package com.restaurantos.common.web;

import org.junit.jupiter.api.Test;
import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class ReasonErrorAttributesTest {
    private final ReasonErrorAttributes attributes = new ReasonErrorAttributes();

    @Test void showsOnlyReasonsChosenByTheApplication() {
        assertEquals("Branch not found", message(new ResponseStatusException(HttpStatus.NOT_FOUND, "Branch not found")));
        assertNull(message(new ResponseStatusException(HttpStatus.NOT_FOUND)));
        assertNull(message(new ResponseStatusException(HttpStatus.CONFLICT, null, new IllegalStateException("SELECT private"))));
        assertNull(message(new IllegalStateException("SELECT private FROM internals")));
    }

    private Object message(Exception failure) {
        var request = new MockHttpServletRequest();
        attributes.resolveException(request, new MockHttpServletResponse(), null, failure);
        return attributes.getErrorAttributes(new ServletWebRequest(request), ErrorAttributeOptions.defaults()).get("message");
    }
}
