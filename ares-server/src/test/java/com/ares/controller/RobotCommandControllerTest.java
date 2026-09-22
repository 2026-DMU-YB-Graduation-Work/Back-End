package com.ares.controller;

import com.ares.time.StorageTime;

import com.ares.domain.entity.Zone;
import com.ares.mqtt.MqttPublisher;
import com.ares.service.RobotCommandService;
import com.ares.service.RobotControlLeaseService;
import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import com.ares.repository.ZoneRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RobotCommandControllerTest {

    @Test
    void acceptsBoundedVectorAndRejectsUnsafeVector() {
        MqttPublisher publisher = mock(MqttPublisher.class);
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotControlLeaseService leases = new RobotControlLeaseService();
        RobotCommandController controller = new RobotCommandController(
                new RobotCommandService(publisher, leases,
                        mock(com.ares.service.RobotSafetyService.class)),
                robots, zones, leases);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null,
                List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        when(robots.findByRobotKey("robot-01")).thenReturn(java.util.Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.ONLINE)
                        .hardwareReady(true).lastSeenAt(StorageTime.now()).build()));
        when(zones.existsByRobotIdAndOperatorAndStatus(
                "robot-01", "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(true);
        when(publisher.publish(eq("robot-01"), any())).thenReturn(true);

        long now = System.currentTimeMillis();
        ResponseEntity<?> accepted = controller.sendMoveCommand(
                "robot-01", Map.of("gait", "MOVE_VECTOR:-0.707,0.707",
                        "issuedAt", now, "controlSession", "session-one"), auth);
        ResponseEntity<?> rejected = controller.sendMoveCommand(
                "robot-01", Map.of("gait", "MOVE_VECTOR:2,0",
                        "issuedAt", now + 1, "controlSession", "session-one"), auth);

        assertEquals(200, accepted.getStatusCode().value());
        assertEquals("MOVE_VECTOR:-0.707,0.707",
                ((Map<?, ?>) accepted.getBody()).get("gait"));
        assertEquals(400, rejected.getStatusCode().value());
        verify(publisher, times(1)).publish(eq("robot-01"), any());
    }

    @Test
    void cameraRelativeAliasesPreserveWasdAndMapLeftToNegativePlannerY() {
        MqttPublisher publisher = mock(MqttPublisher.class);
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotControlLeaseService leases = new RobotControlLeaseService();
        RobotCommandController controller = new RobotCommandController(
                new RobotCommandService(publisher, leases,
                        mock(com.ares.service.RobotSafetyService.class)),
                robots, zones, leases);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        when(robots.findByRobotKey("robot-01")).thenReturn(java.util.Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.ONLINE)
                        .hardwareReady(true).lastSeenAt(StorageTime.now()).build()));
        when(zones.existsByRobotIdAndOperatorAndStatus(
                "robot-01", "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(true);
        when(publisher.publish(eq("robot-01"), any())).thenReturn(true);
        String[][] cases = {
                {"W", "WALK"}, {"S", "BACKWARD"},
                {"A", "TURN_LEFT"}, {"D", "TURN_RIGHT"},
                {"Q", "MOVE_VECTOR:0.000,-1.000"},
                {"STRAFE_LEFT", "MOVE_VECTOR:0.000,-1.000"},
                {"E", "MOVE_VECTOR:0.000,1.000"},
                {"STRAFE_RIGHT", "MOVE_VECTOR:0.000,1.000"},
                // Explicit planner vectors keep their original coordinate contract.
                {"MOVE_VECTOR:0,1", "MOVE_VECTOR:0.000,1.000"},
                {"MOVE_VECTOR:0,-1", "MOVE_VECTOR:0.000,-1.000"}
        };
        long issuedAt = System.currentTimeMillis();
        for (String[] sample : cases) {
            ResponseEntity<?> result = controller.sendMoveCommand(
                    "robot-01", Map.of("gait", sample[0], "issuedAt", issuedAt++,
                            "controlSession", "session-one"), auth);
            assertEquals(200, result.getStatusCode().value(), sample[0]);
            assertEquals(sample[1], ((Map<?, ?>) result.getBody()).get("gait"));
        }
        verify(publisher, times(cases.length)).publish(eq("robot-01"), any());
    }

    @Test
    void vectorBoundarySerializationRemainsAcceptedAndIdempotent() {
        MqttPublisher publisher = mock(MqttPublisher.class);
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotControlLeaseService leases = new RobotControlLeaseService();
        RobotCommandController controller = new RobotCommandController(
                new RobotCommandService(publisher, leases,
                        mock(com.ares.service.RobotSafetyService.class)),
                robots, zones, leases);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        when(robots.findByRobotKey("robot-01")).thenReturn(java.util.Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.ONLINE)
                        .hardwareReady(true).lastSeenAt(StorageTime.now()).build()));
        when(zones.existsByRobotIdAndOperatorAndStatus(
                "robot-01", "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(true);
        when(publisher.publish(eq("robot-01"), any())).thenReturn(true);
        // These wire expectations are also checked by RaspberryPi/test_gait.py.
        String[][] cases = {
                {"MOVE_VECTOR:0.03535534,0.03535534", "MOVE_VECTOR:0.036,0.035"},
                {"MOVE_VECTOR:-0.03535534,-0.03535534", "MOVE_VECTOR:-0.036,-0.035"},
                {"MOVE_VECTOR:0.999847695,0.017452406", "MOVE_VECTOR:0.999,0.017"},
                {"MOVE_VECTOR:-0.017452406,-0.999847695", "MOVE_VECTOR:-0.017,-0.999"}
        };
        long issuedAt = System.currentTimeMillis();
        for (String[] sample : cases) {
            ResponseEntity<?> accepted = controller.sendMoveCommand(
                    "robot-01", Map.of("gait", sample[0], "issuedAt", issuedAt++,
                            "controlSession", "session-one"), auth);
            assertEquals(200, accepted.getStatusCode().value(), sample[0]);
            String encoded = (String) ((Map<?, ?>) accepted.getBody()).get("gait");
            assertEquals(sample[1], encoded);
            ResponseEntity<?> repeated = controller.sendMoveCommand(
                    "robot-01", Map.of("gait", encoded, "issuedAt", issuedAt++,
                            "controlSession", "session-one"), auth);
            assertEquals(200, repeated.getStatusCode().value(), encoded);
            assertEquals(encoded, ((Map<?, ?>) repeated.getBody()).get("gait"));
        }
    }

    @Test
    void rejectsFractionalIssuedAt() {
        MqttPublisher publisher = mock(MqttPublisher.class);
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotControlLeaseService leases = new RobotControlLeaseService();
        RobotCommandController controller = new RobotCommandController(
                new RobotCommandService(publisher, leases, mock(com.ares.service.RobotSafetyService.class)),
                robots, zones, leases);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        when(robots.findByRobotKey("robot-01")).thenReturn(java.util.Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.ONLINE)
                        .hardwareReady(true).lastSeenAt(StorageTime.now()).build()));
        when(zones.existsByRobotIdAndOperatorAndStatus(
                "robot-01", "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(true);

        ResponseEntity<?> response = controller.sendMoveCommand(
                "robot-01", Map.of("gait", "WALK", "issuedAt", 1.5,
                        "controlSession", "session-one"), auth);

        assertEquals(400, response.getStatusCode().value());
    }

    @Test
    void rejectsDelayedCommandAfterNewerCommandWasPublished() {
        MqttPublisher publisher = mock(MqttPublisher.class);
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotControlLeaseService leases = new RobotControlLeaseService();
        RobotCommandController controller = new RobotCommandController(
                new RobotCommandService(publisher, leases, mock(com.ares.service.RobotSafetyService.class)),
                robots, zones, leases);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));

        when(robots.findByRobotKey("robot-01")).thenReturn(java.util.Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.ONLINE)
                        .hardwareReady(true).lastSeenAt(StorageTime.now()).build()));
        when(zones.existsByRobotIdAndOperatorAndStatus(
                "robot-01", "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(true);
        when(publisher.publish(eq("robot-01"), any())).thenReturn(true);

        long now = System.currentTimeMillis();
        ResponseEntity<?> first = controller.sendMoveCommand(
                "robot-01", Map.of("gait", "WALK", "issuedAt", now,
                        "controlSession", "session-one"), auth);
        ResponseEntity<?> stale = controller.sendMoveCommand(
                "robot-01", Map.of("gait", "WALK", "issuedAt", now - 1,
                        "controlSession", "session-one"), auth);

        assertEquals(200, first.getStatusCode().value());
        assertEquals(409, stale.getStatusCode().value());
        verify(publisher, times(1)).publish(eq("robot-01"), any());
    }

    @Test
    void rejectsMovementFromSecondBrowserTabWhileLeaseIsActive() {
        MqttPublisher publisher = mock(MqttPublisher.class);
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotControlLeaseService leases = new RobotControlLeaseService();
        RobotCommandController controller = new RobotCommandController(
                new RobotCommandService(publisher, leases, mock(com.ares.service.RobotSafetyService.class)),
                robots, zones, leases);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        when(robots.findByRobotKey("robot-01")).thenReturn(java.util.Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.ONLINE)
                        .hardwareReady(true).lastSeenAt(StorageTime.now()).build()));
        when(zones.existsByRobotIdAndOperatorAndStatus(
                "robot-01", "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(true);
        when(publisher.publish(eq("robot-01"), any())).thenReturn(true);

        long now = System.currentTimeMillis();
        ResponseEntity<?> firstTab = controller.sendMoveCommand(
                "robot-01", Map.of("gait", "WALK", "issuedAt", now,
                        "controlSession", "first-tab-session"), auth);
        ResponseEntity<?> secondTab = controller.sendMoveCommand(
                "robot-01", Map.of("gait", "TURN_LEFT", "issuedAt", now + 1,
                        "controlSession", "second-tab-session"), auth);

        assertEquals(200, firstTab.getStatusCode().value());
        assertEquals(409, secondTab.getStatusCode().value());
        verify(publisher, times(1)).publish(eq("robot-01"), any());
    }

    @Test
    void rejectsMovementWhenAssignedRobotIsOffline() {
        MqttPublisher publisher = mock(MqttPublisher.class);
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotControlLeaseService leases = new RobotControlLeaseService();
        RobotCommandController controller = new RobotCommandController(
                new RobotCommandService(publisher, leases, mock(com.ares.service.RobotSafetyService.class)),
                robots, zones, leases);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        when(robots.findByRobotKey("robot-01")).thenReturn(java.util.Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.OFFLINE).build()));
        when(zones.existsByRobotIdAndOperatorAndStatus(
                "robot-01", "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(true);

        ResponseEntity<?> response = controller.sendMoveCommand(
                "robot-01", Map.of("gait", "WALK", "issuedAt", System.currentTimeMillis(),
                        "controlSession", "session-one"), auth);

        assertEquals(409, response.getStatusCode().value());
        verify(publisher, times(0)).publish(eq("robot-01"), any());
    }

    @Test
    void rejectsMovementWhenPersistedSafetyInterlockSurvivedRestart() {
        MqttPublisher publisher = mock(MqttPublisher.class);
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotControlLeaseService leases = new RobotControlLeaseService();
        RobotCommandController controller = new RobotCommandController(
                new RobotCommandService(publisher, leases,
                        mock(com.ares.service.RobotSafetyService.class)), robots, zones, leases);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        when(robots.findByRobotKey("robot-01")).thenReturn(java.util.Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.ONLINE)
                        .hardwareReady(true).lastSeenAt(StorageTime.now())
                        .movementInhibited(true).build()));
        when(zones.existsByRobotIdAndOperatorAndStatus(
                "robot-01", "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(true);

        ResponseEntity<?> response = controller.sendMoveCommand(
                "robot-01", Map.of("gait", "WALK", "issuedAt", System.currentTimeMillis(),
                        "controlSession", "session-one"), auth);

        assertEquals(409, response.getStatusCode().value());
        verify(publisher, times(0)).publish(eq("robot-01"), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void emergencyStopReturnsExactAppliedOutcomeCommandId() {
        RobotCommandService commands = mock(RobotCommandService.class);
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotControlLeaseService leases = new RobotControlLeaseService();
        RobotCommandController controller = new RobotCommandController(
                commands, robots, zones, leases);
        var admin = new UsernamePasswordAuthenticationToken(
                "admin", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        when(robots.existsByRobotKey("robot-01")).thenReturn(true);
        when(commands.emergencyStopAndAwaitOutcome("robot-01", 20_000L))
                .thenReturn(new RobotCommandService.StopOutcome(
                        RobotCommandService.StopResult.APPLIED, "exact-stop-id"));

        ResponseEntity<?> response = controller.emergencyStop("robot-01", admin);

        assertEquals(200, response.getStatusCode().value());
        Map<String, Object> body = (Map<String, Object>) response.getBody();
        assertEquals("exact-stop-id", body.get("commandId"));
        assertEquals("APPLIED", body.get("result"));
    }
}
