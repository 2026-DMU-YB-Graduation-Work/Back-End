package com.ares.controller;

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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MissionControllerTest {

    @Test
    void reassigningZoneReleasesPreviousRobot() {
        MissionRepository missions = mock(MissionRepository.class);
        RobotRepository robots = mock(RobotRepository.class);
        UserRepository users = mock(UserRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        SensorLogRepository sensorLogs = mock(SensorLogRepository.class);
        SurvivorMarkRepository survivors = mock(SurvivorMarkRepository.class);
        ResourceAccessService access = mock(ResourceAccessService.class);
        MqttPublisher publisher = mock(MqttPublisher.class);
        MissionController controller = new MissionController(
                missions, robots, users, zones, sensorLogs, survivors, access,
                new RobotCommandService(publisher, new RobotControlLeaseService()));
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));

        Mission mission = Mission.builder().id(1L).status(Mission.MissionStatus.IN_PROGRESS).build();
        Zone zone = Zone.builder().id(2L).mission(mission)
                .operator("operator1").robotId("robot-old").status(Zone.ZoneStatus.RUNNING).build();
        Robot oldRobot = Robot.builder().robotKey("robot-old").usageStatus(Robot.UsageStatus.IN_USE).build();
        Robot newRobot = Robot.builder().robotKey("robot-new").status(Robot.RobotStatus.ONLINE)
                .usageStatus(Robot.UsageStatus.AVAILABLE).build();
        User operator = User.builder().username("operator1").status(User.UserStatus.APPROVED).build();

        when(zones.findByIdForUpdate(2L)).thenReturn(Optional.of(zone));
        when(zones.findTopByOperatorAndStatusOrderByIdDesc(
                "operator1", Zone.ZoneStatus.RUNNING)).thenReturn(Optional.of(zone));
        when(robots.findByRobotKeyForUpdate("robot-new")).thenReturn(Optional.of(newRobot));
        when(users.findByUsername("operator1")).thenReturn(Optional.of(operator));
        when(robots.findByRobotKey("robot-old")).thenReturn(Optional.of(oldRobot));
        when(zones.save(zone)).thenReturn(zone);
        when(publisher.publish(org.mockito.ArgumentMatchers.eq("robot-old"),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);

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
        MqttPublisher publisher = mock(MqttPublisher.class);
        MissionController controller = new MissionController(
                missions, robots, users, zones, sensorLogs, survivors, access,
                new RobotCommandService(publisher, new RobotControlLeaseService()));
        var auth = new UsernamePasswordAuthenticationToken(
                "operator1", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));

        Mission mission = Mission.builder().id(1L).status(Mission.MissionStatus.IN_PROGRESS).build();
        Zone zone = Zone.builder().id(2L).mission(mission).operator("operator1")
                .robotId("robot-01").status(Zone.ZoneStatus.RUNNING).build();
        Robot robot = Robot.builder().robotKey("robot-01")
                .usageStatus(Robot.UsageStatus.IN_USE).build();
        when(zones.findByIdForUpdate(2L)).thenReturn(Optional.of(zone));
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(robot));
        when(publisher.publish(org.mockito.ArgumentMatchers.eq("robot-01"),
                org.mockito.ArgumentMatchers.any())).thenReturn(false);

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.abortZone(2L, auth));

        assertEquals(Zone.ZoneStatus.RUNNING, zone.getStatus());
        assertEquals("operator1", zone.getOperator());
        assertEquals("robot-01", zone.getRobotId());
        assertEquals(Robot.UsageStatus.IN_USE, robot.getUsageStatus());
        verify(zones, never()).save(zone);
        verify(robots, never()).save(robot);
    }
}
