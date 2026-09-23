package com.ares.controller;

import com.ares.domain.dto.RobotStatusSnapshotDto;
import com.ares.domain.entity.Zone;
import com.ares.repository.ZoneRepository;
import com.ares.service.RobotStatusService;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class RobotStatusControllerTest {

    @Test
    void assignedOperatorMayReadLateJoinSnapshot() {
        RobotStatusService service = mock(RobotStatusService.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotStatusController controller = new RobotStatusController(service, zones);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator", "", List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        var snapshot = new RobotStatusSnapshotDto(
                "ROBOT_STATUS", "robot-01", "ONLINE", true, null, 10L, 11L);
        when(zones.existsByRobotIdAndOperatorAndStatus(
                "robot-01", "operator", Zone.ZoneStatus.RUNNING)).thenReturn(true);
        when(service.snapshot("robot-01")).thenReturn(snapshot);

        var response = controller.getStatus("robot-01", auth);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(snapshot, response.getBody());
    }

    @Test
    void unassignedOperatorCannotObserveStatusReason() {
        RobotStatusService service = mock(RobotStatusService.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotStatusController controller = new RobotStatusController(service, zones);
        var auth = new UsernamePasswordAuthenticationToken(
                "other", "", List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));

        var response = controller.getStatus("robot-01", auth);

        assertEquals(403, response.getStatusCode().value());
        verifyNoInteractions(service);
    }

    @Test
    void adminMayReadAnyRobotSnapshot() {
        RobotStatusService service = mock(RobotStatusService.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotStatusController controller = new RobotStatusController(service, zones);
        var auth = new UsernamePasswordAuthenticationToken(
                "admin", "", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        when(service.snapshot("robot-01")).thenReturn(new RobotStatusSnapshotDto(
                "ROBOT_STATUS", "robot-01", "OFFLINE", false,
                "MQTT_LWT", 10L, 11L));

        assertEquals(200, controller.getStatus("robot-01", auth).getStatusCode().value());
        verifyNoInteractions(zones);
    }
}
