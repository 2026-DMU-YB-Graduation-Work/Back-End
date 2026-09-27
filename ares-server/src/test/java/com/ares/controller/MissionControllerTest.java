package com.ares.controller;

import com.ares.time.StorageTime;

import com.ares.domain.entity.Mission;
import com.ares.domain.entity.Robot;
import com.ares.domain.entity.Zone;
import com.ares.domain.entity.User;
import com.ares.repository.*;
import com.ares.service.ResourceAccessService;
import com.ares.service.RobotCommandService;
import com.ares.service.RobotControlLeaseService;
import com.ares.mqtt.MqttPublisher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MissionControllerTest {

    @Test
    void refusesAssignmentWhenRobotHasPersistedMovementInterlock() {
        MissionRepository missions = mock(MissionRepository.class);
        RobotRepository robots = mock(RobotRepository.class);
        UserRepository users = mock(UserRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        MissionController controller = new MissionController(
                missions, robots, users, zones, mock(SensorLogRepository.class),
                mock(SurvivorMarkRepository.class), mock(ResourceAccessService.class),
                mock(RobotCommandService.class));
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        Mission mission = Mission.builder().id(1L).status(Mission.MissionStatus.IN_PROGRESS).build();
        Zone zone = Zone.builder().id(2L).mission(mission).status(Zone.ZoneStatus.READY).build();
        Robot inhibited = Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.ONLINE)
                .hardwareReady(true).movementInhibited(true)
                .lastSeenAt(StorageTime.now())
                .usageStatus(Robot.UsageStatus.AVAILABLE).build();
        when(users.findByUsername("operator1")).thenReturn(Optional.of(
                User.builder().username("operator1").status(User.UserStatus.APPROVED).build()));
        when(zones.findByIdForUpdate(2L)).thenReturn(Optional.of(zone));
        when(zones.findTopByOperatorAndStatusOrderByIdDesc(
                "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(Optional.empty());
        when(robots.findByRobotKeyForUpdate("robot-01")).thenReturn(Optional.of(inhibited));

        var response = controller.assignOperatorAndRobot(
                2L, Map.of("robotId", "robot-01"), auth);

        assertEquals(409, response.getStatusCode().value());
        assertTrue(response.getBody().toString().contains("안전 정지 잠금"));
        assertTrue(inhibited.isMovementInhibited());
        verify(robots, never()).save(inhibited);
        verify(zones, never()).save(zone);
    }

    @ParameterizedTest
    @CsvSource({
            "ONLINE, true, 6, 최근 5초",
            "ONLINE, true, -1, 최근 5초",
            "ONLINE, false, 0, 하드웨어 준비",
            "OFFLINE, false, 0, 온라인 상태",
            "ERROR, false, 0, 온라인 상태"
    })
    void refusesAssignmentWithSpecificReadinessReason(
            Robot.RobotStatus status, boolean hardwareReady, int ageSeconds, String reason) {
        MissionRepository missions = mock(MissionRepository.class);
        RobotRepository robots = mock(RobotRepository.class);
        UserRepository users = mock(UserRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        MissionController controller = new MissionController(
                missions, robots, users, zones, mock(SensorLogRepository.class),
                mock(SurvivorMarkRepository.class), mock(ResourceAccessService.class),
                mock(RobotCommandService.class));
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        Mission mission = Mission.builder().id(1L).status(Mission.MissionStatus.IN_PROGRESS).build();
        Zone zone = Zone.builder().id(2L).mission(mission).status(Zone.ZoneStatus.READY).build();
        Robot stale = Robot.builder().robotKey("robot-01").status(status)
                .hardwareReady(hardwareReady)
                .lastSeenAt(ageSeconds < 0 ? null : StorageTime.now().minusSeconds(ageSeconds))
                .usageStatus(Robot.UsageStatus.AVAILABLE).build();
        when(users.findByUsername("operator1")).thenReturn(Optional.of(
                User.builder().username("operator1").status(User.UserStatus.APPROVED).build()));
        when(zones.findByIdForUpdate(2L)).thenReturn(Optional.of(zone));
        when(zones.findTopByOperatorAndStatusOrderByIdDesc(
                "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(Optional.empty());
        when(robots.findByRobotKeyForUpdate("robot-01")).thenReturn(Optional.of(stale));

        var response = controller.assignOperatorAndRobot(
                2L, Map.of("robotId", "robot-01"), auth);

        assertEquals(409, response.getStatusCode().value());
        assertTrue(response.getBody().toString().contains(reason));
        assertEquals(Zone.ZoneStatus.READY, zone.getStatus());
        assertEquals(Robot.UsageStatus.AVAILABLE, stale.getUsageStatus());
        verify(robots, never()).save(stale);
        verify(zones, never()).save(zone);
    }

    @Test
    void reassigningZoneReleasesPreviousRobot() {
        MissionRepository missions = mock(MissionRepository.class);
        RobotRepository robots = mock(RobotRepository.class);
        UserRepository users = mock(UserRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        SensorLogRepository sensorLogs = mock(SensorLogRepository.class);
        SurvivorMarkRepository survivors = mock(SurvivorMarkRepository.class);
        ResourceAccessService access = mock(ResourceAccessService.class);
        RobotCommandService commands = mock(RobotCommandService.class);
        when(commands.emergencyStopAndAwaitApplied(org.mockito.ArgumentMatchers.eq("robot-old"),
                org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(RobotCommandService.StopResult.APPLIED);
        MissionController controller = new MissionController(
                missions, robots, users, zones, sensorLogs, survivors, access,
                commands);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));

        Mission mission = Mission.builder().id(1L).status(Mission.MissionStatus.IN_PROGRESS).build();
        Zone zone = Zone.builder().id(2L).mission(mission)
                .operator("operator1").robotId("robot-old").status(Zone.ZoneStatus.RUNNING).build();
        Robot oldRobot = Robot.builder().robotKey("robot-old").usageStatus(Robot.UsageStatus.IN_USE).build();
        Robot newRobot = Robot.builder().robotKey("robot-new").status(Robot.RobotStatus.ONLINE)
                .hardwareReady(true).lastSeenAt(StorageTime.now())
                .usageStatus(Robot.UsageStatus.AVAILABLE).build();
        User operator = User.builder().username("operator1").status(User.UserStatus.APPROVED).build();

        when(zones.findByIdForUpdate(2L)).thenReturn(Optional.of(zone));
        when(zones.findTopByOperatorAndStatusOrderByIdDesc(
                "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(Optional.of(zone));
        when(robots.findByRobotKeyForUpdate("robot-new")).thenReturn(Optional.of(newRobot));
        when(users.findByUsername("operator1")).thenReturn(Optional.of(operator));
        when(robots.findByRobotKey("robot-old")).thenReturn(Optional.of(oldRobot));
        when(zones.save(zone)).thenReturn(zone);
        var response = controller.assignOperatorAndRobot(
                2L, Map.of("operator", "someone-else", "robotId", "robot-new"), auth);

        assertEquals(200, response.getStatusCode().value());
        assertEquals("operator1", zone.getOperator());
        assertEquals("robot-new", zone.getRobotId());
        assertEquals(Robot.UsageStatus.AVAILABLE, oldRobot.getUsageStatus());
        assertEquals(Robot.UsageStatus.IN_USE, newRobot.getUsageStatus());
        verify(robots).save(oldRobot);
        verify(robots).save(newRobot);
    }

    @Test
    void abortKeepsAssignmentWhenSafetyStopCannotBePublished() {
        MissionRepository missions = mock(MissionRepository.class);
        RobotRepository robots = mock(RobotRepository.class);
        UserRepository users = mock(UserRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        SensorLogRepository sensorLogs = mock(SensorLogRepository.class);
        SurvivorMarkRepository survivors = mock(SurvivorMarkRepository.class);
        ResourceAccessService access = mock(ResourceAccessService.class);
        RobotCommandService commands = mock(RobotCommandService.class);
        when(commands.emergencyStopAndAwaitApplied(org.mockito.ArgumentMatchers.eq("robot-01"),
                org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(RobotCommandService.StopResult.BROKER_UNAVAILABLE);
        MissionController controller = new MissionController(
                missions, robots, users, zones, sensorLogs, survivors, access,
                commands);
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));

        Mission mission = Mission.builder().id(1L).status(Mission.MissionStatus.IN_PROGRESS).build();
        Zone zone = Zone.builder().id(2L).mission(mission).operator("operator1")
                .robotId("robot-01").status(Zone.ZoneStatus.RUNNING).build();
        Robot robot = Robot.builder().robotKey("robot-01")
                .usageStatus(Robot.UsageStatus.IN_USE).build();
        when(zones.findByIdForUpdate(2L)).thenReturn(Optional.of(zone));
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(robot));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.abortZone(2L, auth));

        assertEquals(Zone.ZoneStatus.RUNNING, zone.getStatus());
        assertEquals("operator1", zone.getOperator());
        assertEquals("robot-01", zone.getRobotId());
        assertEquals(Robot.UsageStatus.IN_USE, robot.getUsageStatus());
        verify(zones, never()).save(zone);
        verify(robots, never()).save(robot);
    }

    @Test
    void abortKeepsAssignmentWhenSafetyStopFailsOrTimesOut() {
        for (RobotCommandService.StopResult result : List.of(
                RobotCommandService.StopResult.FAILED,
                RobotCommandService.StopResult.TIMEOUT)) {
            MissionRepository missions = mock(MissionRepository.class);
            RobotRepository robots = mock(RobotRepository.class);
            UserRepository users = mock(UserRepository.class);
            ZoneRepository zones = mock(ZoneRepository.class);
            SensorLogRepository sensorLogs = mock(SensorLogRepository.class);
            SurvivorMarkRepository survivors = mock(SurvivorMarkRepository.class);
            ResourceAccessService access = mock(ResourceAccessService.class);
            RobotCommandService commands = mock(RobotCommandService.class);
            when(commands.emergencyStopAndAwaitApplied(
                    org.mockito.ArgumentMatchers.eq("robot-01"),
                    org.mockito.ArgumentMatchers.anyLong())).thenReturn(result);
            MissionController controller = new MissionController(
                    missions, robots, users, zones, sensorLogs, survivors, access, commands);
            var auth = new UsernamePasswordAuthenticationToken(
                    "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
            Mission mission = Mission.builder().id(1L)
                    .status(Mission.MissionStatus.IN_PROGRESS).build();
            Zone zone = Zone.builder().id(2L).mission(mission).operator("operator1")
                    .robotId("robot-01").status(Zone.ZoneStatus.RUNNING).build();
            Robot robot = Robot.builder().robotKey("robot-01")
                    .usageStatus(Robot.UsageStatus.IN_USE).build();
            when(zones.findByIdForUpdate(2L)).thenReturn(Optional.of(zone));
            when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(robot));

            assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> controller.abortZone(2L, auth));
            assertEquals(Zone.ZoneStatus.RUNNING, zone.getStatus());
            assertEquals("robot-01", zone.getRobotId());
            assertEquals(Robot.UsageStatus.IN_USE, robot.getUsageStatus());
            verify(zones, never()).save(zone);
            verify(robots, never()).save(robot);
        }
    }
}
