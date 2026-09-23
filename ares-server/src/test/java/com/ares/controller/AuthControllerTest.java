package com.ares.controller;

import com.ares.domain.dto.AuthDto;
import com.ares.security.LoginAttemptGuard;
import com.ares.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthControllerTest {

    @Test
    void successfulRegistrationDoesNotConsumeFailureQuota() {
        AuthService authService = mock(AuthService.class);
        LoginAttemptGuard guard = mock(LoginAttemptGuard.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        AuthController controller = new AuthController(authService, guard);
        AuthDto.RegisterRequest registration = new AuthDto.RegisterRequest();

        var response = controller.register(registration, request);

        assertEquals(200, response.getStatusCode().value());
        verify(guard).recordSuccess("register:127.0.0.1");
        verify(guard, never()).recordFailure("register:127.0.0.1");
    }
}
