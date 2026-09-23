package com.ares.controller;

import com.ares.domain.dto.RobotResponseDto;
import com.ares.domain.dto.RobotVideoUpdateDto;
import com.ares.domain.entity.Robot;
import com.ares.service.RobotService;
import com.ares.service.RobotNotFoundException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RobotControllerTest {

    @Test
    void nonAdminRobotSummaryDoesNotExposeDetailedHardwareReason() {
        Robot robot = Robot.builder()
                .robotKey("robot-01")
                .status(Robot.RobotStatus.ERROR)
                .hardwareReady(false)
                .statusReason("I2C_TIMEOUT")
                .build();

        RobotResponseDto publicView = new RobotResponseDto(robot).withoutVideoUrl();

        assertNull(publicView.getStatusReason());
        assertEquals(false, publicView.isHardwareReady());
    }

    @Test
    void updatesVideoUrlUsingRobotKey() {
        RobotService service = mock(RobotService.class);
        RobotController controller = new RobotController(service);
        String videoUrl = "http://192.168.0.31:5000/video_feed";
        Robot robot = Robot.builder()
                .id(1L)
                .robotKey("robot-01")
                .videoUrl(videoUrl)
                .status(Robot.RobotStatus.ONLINE)
                .build();
        when(service.updateRobotVideoUrl("robot-01", videoUrl))
                .thenReturn(new RobotResponseDto(robot));

        var response = controller.updateRobotVideo(
                "robot-01", new RobotVideoUpdateDto(videoUrl));

        assertEquals(200, response.getStatusCode().value());
        verify(service).updateRobotVideoUrl("robot-01", videoUrl);
    }

    @Test
    void returnsBadRequestWhenVideoUrlIsRejected() {
        RobotService service = mock(RobotService.class);
        RobotController controller = new RobotController(service);
        when(service.updateRobotVideoUrl("robot-01", "http://invalid/video_feed"))
                .thenThrow(new IllegalArgumentException("허용 목록에 등록된 로봇 영상 호스트만 사용할 수 있습니다."));

        var response = controller.updateRobotVideo(
                "robot-01", new RobotVideoUpdateDto("http://invalid/video_feed"));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("허용 목록에 등록된 로봇 영상 호스트만 사용할 수 있습니다.", response.getBody());
    }

    @Test
    void returnsNotFoundWhenRobotKeyDoesNotExist() {
        RobotService service = mock(RobotService.class);
        RobotController controller = new RobotController(service);
        String videoUrl = "http://192.168.0.31:5000/video_feed";
        when(service.updateRobotVideoUrl("missing-robot", videoUrl))
                .thenThrow(new RobotNotFoundException("존재하지 않는 로봇 Key입니다."));

        var response = controller.updateRobotVideo(
                "missing-robot", new RobotVideoUpdateDto(videoUrl));

        assertEquals(404, response.getStatusCode().value());
    }
}
