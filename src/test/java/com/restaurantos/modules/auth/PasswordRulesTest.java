package com.restaurantos.modules.auth;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class PasswordRulesTest {
    @Test void acceptsTwelveCharactersThroughSeventyTwoBytes() {
        assertDoesNotThrow(() -> PasswordRules.require("a".repeat(12)));
        assertDoesNotThrow(() -> PasswordRules.require("a".repeat(72)));
    }

    @Test void refusesShortBlankAndPasswordsBcryptCannotHold() {
        for (String invalid : new String[]{null, "", "a".repeat(11), " ".repeat(20), "a".repeat(73), "é".repeat(37)})
            assertThrows(ResponseStatusException.class, () -> PasswordRules.require(invalid));
    }
}
