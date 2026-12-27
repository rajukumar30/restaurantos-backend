package com.restaurantos.common.web;

import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.web.servlet.error.DefaultErrorAttributes;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * Returns the reason the application chose for a refusal, such as "Your current password is incorrect."
 * Messages of any other exception stay hidden because they can contain SQL or other internals.
 */
@Component
public class ReasonErrorAttributes extends DefaultErrorAttributes {
    @Override
    public Map<String, Object> getErrorAttributes(WebRequest request, ErrorAttributeOptions options) {
        Map<String, Object> attributes = super.getErrorAttributes(request, options);
        if (getError(request) instanceof ResponseStatusException refusal && refusal.getReason() != null)
            attributes.put("message", refusal.getReason());
        return attributes;
    }
}
