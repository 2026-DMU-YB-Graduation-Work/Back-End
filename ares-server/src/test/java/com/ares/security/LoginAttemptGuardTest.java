package com.ares.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LoginAttemptGuardTest {

    @Test
    void blocksAfterFiveFailuresAndClearsAfterSuccess() {
        LoginAttemptGuard guard = new LoginAttemptGuard();
        String key = "127.0.0.1:test-user";

        for (int i = 0; i < 5; i++) guard.recordFailure(key);
        assertThrows(IllegalArgumentException.class, () -> guard.checkAllowed(key));

        guard.recordSuccess(key);
        assertDoesNotThrow(() -> guard.checkAllowed(key));
    }
}
