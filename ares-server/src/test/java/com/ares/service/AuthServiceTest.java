package com.ares.service;

import com.ares.domain.dto.AuthDto;
import com.ares.domain.entity.User;
import com.ares.repository.UserRepository;
import com.ares.security.JwtProvider;
import com.ares.security.LoginAttemptGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final JwtProvider jwt = mock(JwtProvider.class);
    private final LoginAttemptGuard guard = mock(LoginAttemptGuard.class);
    private final AuthService service = new AuthService(users, encoder, jwt, guard);

    static Stream<String> passwordsAtByteLimit() {
        return Stream.of("a".repeat(72), "가".repeat(24), "😀".repeat(18));
    }

    static Stream<String> passwordsOverByteLimit() {
        return passwordsAtByteLimit().map(password -> password + "a");
    }

    @ParameterizedTest
    @MethodSource("passwordsOverByteLimit")
    void registrationRejectsPasswordsOver72Utf8BytesBeforeHashing(String password) {
        var exception = assertThrows(IllegalArgumentException.class,
                () -> service.register(registration(password)));

        assertTrue(exception.getMessage().contains("72바이트"));
        verifyNoInteractions(users, encoder, jwt);
    }

    @ParameterizedTest
    @MethodSource("passwordsOverByteLimit")
    void loginRejectsPasswordsOver72Utf8BytesBeforeMatching(String password) {
        var exception = assertThrows(IllegalArgumentException.class,
                () -> service.login(login(password), "127.0.0.1"));

        assertTrue(exception.getMessage().contains("72바이트"));
        verifyNoInteractions(users, encoder, jwt);
    }

    @ParameterizedTest
    @MethodSource("passwordsAtByteLimit")
    void registrationAcceptsExactly72Utf8Bytes(String password) {
        when(encoder.encode(password)).thenReturn("encoded-password");

        service.register(registration(password));

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).saveAndFlush(saved.capture());
        assertEquals("encoded-password", saved.getValue().getPassword());
        assertEquals(User.Role.OPERATOR, saved.getValue().getRole());
        assertEquals(User.UserStatus.PENDING, saved.getValue().getStatus());
    }

    @ParameterizedTest
    @MethodSource("passwordsAtByteLimit")
    void loginAcceptsExactly72Utf8BytesWithRealBcrypt(String password) {
        PasswordEncoder bcrypt = new BCryptPasswordEncoder(4);
        User user = User.builder().id(1L).username("operator")
                .password(bcrypt.encode(password))
                .role(User.Role.OPERATOR).status(User.UserStatus.APPROVED).build();
        when(users.findByUsername("operator")).thenReturn(Optional.of(user));
        when(jwt.generate("operator", "OPERATOR")).thenReturn("test-token");
        AuthService realEncoderService = new AuthService(users, bcrypt, jwt, guard);

        assertEquals("test-token", realEncoderService.login(login(password), "127.0.0.1").getToken());
        verify(guard).recordSuccess("127.0.0.1:operator");
    }

    @Test
    void registrationStillRejectsPasswordsShorterThanEightCharacters() {
        assertThrows(IllegalArgumentException.class,
                () -> service.register(registration("1234567")));
        verifyNoInteractions(users, encoder);
    }

    private static AuthDto.RegisterRequest registration(String password) {
        AuthDto.RegisterRequest request = new AuthDto.RegisterRequest();
        request.setUsername("operator");
        request.setPassword(password);
        request.setPasswordCheck(password);
        request.setName("Operator");
        return request;
    }

    private static AuthDto.LoginRequest login(String password) {
        AuthDto.LoginRequest request = new AuthDto.LoginRequest();
        request.setUsername("operator");
        request.setPassword(password);
        return request;
    }
}
