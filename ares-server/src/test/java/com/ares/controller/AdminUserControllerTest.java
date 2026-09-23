package com.ares.controller;

import com.ares.domain.entity.User;
import com.ares.repository.UserRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminUserControllerTest {

    @Test
    void storesRejectionReasonForPendingOperator() {
        UserRepository users = mock(UserRepository.class);
        AdminUserController controller = new AdminUserController(users);
        User user = User.builder()
                .id(1L)
                .username("operator")
                .role(User.Role.OPERATOR)
                .status(User.UserStatus.PENDING)
                .build();
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(user));

        var response = controller.rejectUser(1L, new AdminUserController.RejectRequest("미등록 직원"));

        assertEquals(200, response.getStatusCode().value());
        assertEquals(User.UserStatus.REJECTED, user.getStatus());
        assertEquals("미등록 직원", user.getRejectionReason());
        assertNull(user.getApprovedAt());
    }

    @Test
    void neverRejectsAdministrator() {
        UserRepository users = mock(UserRepository.class);
        AdminUserController controller = new AdminUserController(users);
        User admin = User.builder()
                .id(1L)
                .username("admin")
                .role(User.Role.ADMIN)
                .status(User.UserStatus.PENDING)
                .build();
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(admin));

        var response = controller.rejectUser(1L, new AdminUserController.RejectRequest("test"));

        assertEquals(409, response.getStatusCode().value());
        assertEquals(User.UserStatus.PENDING, admin.getStatus());
    }
}
