package com.ares.service;

import com.ares.domain.entity.Robot;
import com.ares.domain.dto.RobotRequestDto;
import com.ares.repository.RobotRepository;
import com.ares.repository.ZoneRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.same;
import org.springframework.test.util.ReflectionTestUtils;

class RobotServiceTest {

    @Test
    void registersRobotWithValidatedVideoUrl() {
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotService service = new RobotService(robots, zones);
        ReflectionTestUtils.setField(service, "allowedVideoHosts", "192.168.0.21");
        RobotRequestDto request = new RobotRequestDto();
        request.setRobotKey("robot-01");
        request.setVideoUrl("http://192.168.0.21:5000/video_feed");
        when(robots.save(org.mockito.ArgumentMatchers.any(Robot.class)))
                .thenAnswer(invocation -> {
                    Robot robot = invocation.getArgument(0);
                    robot.setId(1L);
                    return robot;
                });

        var response = service.registerRobot(request);

        assertEquals("robot-01", response.getRobotKey());
        assertEquals("http://192.168.0.21:5000/video_feed", response.getVideoUrl());
    }

    @Test
    void rejectsVideoUrlThatCanTargetArbitraryPath() {
        RobotService service = new RobotService(mock(RobotRepository.class), mock(ZoneRepository.class));
        ReflectionTestUtils.setField(service, "allowedVideoHosts", "127.0.0.1");
        RobotRequestDto request = new RobotRequestDto();
        request.setRobotKey("robot-01");
        request.setVideoUrl("http://127.0.0.1:8086/api/admin/users");

        assertThrows(IllegalArgumentException.class, () -> service.registerRobot(request));
    }

    @Test
    void rejectsRobotKeyThatCanBreakMqttTopic() {
        RobotService service = new RobotService(mock(RobotRepository.class), mock(ZoneRepository.class));
        ReflectionTestUtils.setField(service, "allowedVideoHosts", "192.168.0.21");
        RobotRequestDto request = new RobotRequestDto();
        request.setRobotKey("robot/+/command");
        request.setVideoUrl("http://192.168.0.21:5000/video_feed");

        assertThrows(IllegalArgumentException.class, () -> service.registerRobot(request));
    }

    @Test
    void refusesToDeleteAssignedRobot() {
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        RobotService service = new RobotService(robots, zones);
        Robot robot = Robot.builder().id(1L).robotKey("robot-01").build();

        when(robots.findById(1L)).thenReturn(Optional.of(robot));
        when(zones.existsByRobotId("robot-01")).thenReturn(true);

        assertThrows(IllegalArgumentException.class, () -> service.deleteRobot(1L));
        verify(robots, never()).delete(robot);
    }

    @Test
    void updatesRegisteredRobotWithValidatedJetsonVideoUrl() {
        RobotRepository robots = mock(RobotRepository.class);
        RobotService service = new RobotService(robots, mock(ZoneRepository.class));
        ReflectionTestUtils.setField(service, "allowedVideoHosts", "192.168.0.31");
        Robot robot = Robot.builder()
                .id(1L)
                .robotKey("robot-01")
                .videoUrl("http://192.168.0.21:5000/video_feed")
                .status(Robot.RobotStatus.ONLINE)
                .build();
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(robot));
        when(robots.save(robot)).thenReturn(robot);

        var response = service.updateRobotVideoUrl(
                "robot-01", "http://192.168.0.31:5000/video_feed");

        assertEquals("http://192.168.0.31:5000/video_feed", response.getVideoUrl());
        assertEquals(Robot.RobotStatus.ONLINE, robot.getStatus());
        verify(robots).save(same(robot));
    }

    @Test
    void rejectsDisallowedJetsonVideoUrlWithoutChangingRegisteredRobot() {
        RobotRepository robots = mock(RobotRepository.class);
        RobotService service = new RobotService(robots, mock(ZoneRepository.class));
        ReflectionTestUtils.setField(service, "allowedVideoHosts", "192.168.0.31");

        assertThrows(IllegalArgumentException.class, () -> service.updateRobotVideoUrl(
                "robot-01", "http://192.168.0.99:5000/video_feed"));

        verify(robots, never()).findByRobotKey("robot-01");
    }

    @Test
    void rejectsInvalidRobotKeyWhenUpdatingVideoUrl() {
        RobotRepository robots = mock(RobotRepository.class);
        RobotService service = new RobotService(robots, mock(ZoneRepository.class));
        ReflectionTestUtils.setField(service, "allowedVideoHosts", "192.168.0.31");

        assertThrows(IllegalArgumentException.class, () -> service.updateRobotVideoUrl(
                "robot/+/command", "http://192.168.0.31:5000/video_feed"));

        verify(robots, never()).findByRobotKey(org.mockito.ArgumentMatchers.anyString());
    }
}
