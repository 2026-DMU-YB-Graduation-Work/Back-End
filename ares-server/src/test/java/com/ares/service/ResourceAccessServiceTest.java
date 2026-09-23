package com.ares.service;

import com.ares.domain.entity.Zone;
import com.ares.repository.ZoneRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ResourceAccessServiceTest {

    @Test
    void operatorCanOnlyAccessAssignedRunningRobot() {
        ZoneRepository zones = mock(ZoneRepository.class);
        ResourceAccessService service = new ResourceAccessService(zones);
        var operator = new UsernamePasswordAuthenticationToken(
                "operator", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        when(zones.existsByRobotIdAndOperatorAndStatus(
                "robot-01", "operator", Zone.ZoneStatus.RUNNING)).thenReturn(true);

        assertDoesNotThrow(() -> service.requireRobotAccess(operator, "robot-01"));
        assertThrows(AccessDeniedException.class,
                () -> service.requireRobotAccess(operator, "robot-02"));
    }

    @Test
    void adminCanAccessAnyRobot() {
        ResourceAccessService service = new ResourceAccessService(mock(ZoneRepository.class));
        var admin = new UsernamePasswordAuthenticationToken(
                "admin", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));

        assertDoesNotThrow(() -> service.requireRobotAccess(admin, "robot-any"));
    }
}
