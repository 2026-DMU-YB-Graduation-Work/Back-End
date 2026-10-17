package com.ares.config;

import com.ares.domain.entity.User;
import com.ares.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DataInitializerTest {
    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final DataInitializer initializer = new DataInitializer(users, encoder);

    static Stream<String> passwordsAtByteLimit() {
        return Stream.of("a".repeat(72), "가".repeat(24), "😀".repeat(18));
    }

    static Stream<String> passwordsOverByteLimit() {
        return passwordsAtByteLimit().map(password -> password + "a");
    }

    @ParameterizedTest
    @MethodSource("passwordsAtByteLimit")
    void createsAdminWithExactly72Utf8Bytes(String password) throws Exception {
        configure(password);
        when(encoder.encode(password)).thenReturn("encoded-admin-password");

        initializer.run();

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).saveAndFlush(saved.capture());
        assertEquals("encoded-admin-password", saved.getValue().getPassword());
        assertEquals(User.Role.ADMIN, saved.getValue().getRole());
        assertEquals(User.UserStatus.APPROVED, saved.getValue().getStatus());
    }

    @ParameterizedTest
    @MethodSource("passwordsOverByteLimit")
    void rejectsAdminPasswordOver72Utf8BytesBeforeHashing(String password) {
        configure(password);

        var exception = assertThrows(IllegalStateException.class, initializer::run);

        assertTrue(exception.getMessage().contains("72바이트"));
        verifyNoInteractions(users, encoder);
    }

    @Test
    void stillRejectsAdminPasswordShorterThanTwelveCharacters() {
        configure("a".repeat(11));

        assertThrows(IllegalStateException.class, initializer::run);

        verifyNoInteractions(users, encoder);
    }

    private void configure(String password) {
        ReflectionTestUtils.setField(initializer, "bootstrapAdminUsername", "admin");
        ReflectionTestUtils.setField(initializer, "bootstrapAdminPassword", password);
    }
}
