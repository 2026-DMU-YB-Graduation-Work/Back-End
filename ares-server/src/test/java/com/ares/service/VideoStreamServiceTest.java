package com.ares.service;

import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VideoStreamServiceTest {

    @Test
    void rejectsHostOutsideExplicitAllowlistBeforeConnecting() {
        RobotRepository robots = mock(RobotRepository.class);
        VideoStreamService service = new VideoStreamService(robots);
        ReflectionTestUtils.setField(service, "accessKey", "test-key");
        ReflectionTestUtils.setField(service, "allowedHosts", "192.168.0.21");
        Robot robot = Robot.builder()
                .robotKey("robot-01")
                .videoUrl("http://169.254.169.254/video_feed")
                .build();
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(robot));

        assertThrows(IOException.class,
                () -> service.proxy("robot-01", new ByteArrayOutputStream()));
    }
}
