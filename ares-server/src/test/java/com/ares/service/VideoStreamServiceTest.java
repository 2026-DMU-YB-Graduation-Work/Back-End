package com.ares.service;

import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Optional;

import com.sun.net.httpserver.HttpServer;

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

    @Test
    void rejectsLegacyAllowedHostUrlWithWrongPathBeforeSendingAccessKey() {
        RobotRepository robots = mock(RobotRepository.class);
        VideoStreamService service = new VideoStreamService(robots);
        ReflectionTestUtils.setField(service, "accessKey", "x".repeat(32));
        ReflectionTestUtils.setField(service, "allowedHosts", "127.0.0.1");
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01")
                        .videoUrl("http://127.0.0.1/internal?token=leak").build()));

        assertThrows(IOException.class,
                () -> service.proxy("robot-01", new ByteArrayOutputStream()));
    }

    @Test
    void rejectsSuccessfulUpstreamResponseThatIsNotMultipartMjpeg() throws Exception {
        HttpServer upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/video_feed", exchange -> {
            byte[] body = "not-a-stream".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.start();
        try {
            RobotRepository robots = mock(RobotRepository.class);
            VideoStreamService service = new VideoStreamService(robots);
            ReflectionTestUtils.setField(service, "accessKey", "x".repeat(32));
            ReflectionTestUtils.setField(service, "allowedHosts", "127.0.0.1");
            Robot robot = Robot.builder().robotKey("robot-01")
                    .videoUrl("http://127.0.0.1:" + upstream.getAddress().getPort() + "/video_feed")
                    .build();
            when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(robot));
            ByteArrayOutputStream output = new ByteArrayOutputStream();

            assertThrows(IOException.class, () -> service.proxy("robot-01", output));
            org.junit.jupiter.api.Assertions.assertEquals(0, output.size());
        } finally {
            upstream.stop(0);
        }
    }

    @Test
    void rechecksAuthorizationBeforeForwardingStreamBytes() throws Exception {
        HttpServer upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/video_feed", exchange -> {
            byte[] body = new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xd9};
            exchange.getResponseHeaders().set(
                    "Content-Type", "multipart/x-mixed-replace;boundary=frame");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.start();
        try {
            RobotRepository robots = mock(RobotRepository.class);
            VideoStreamService service = new VideoStreamService(robots);
            ReflectionTestUtils.setField(service, "accessKey", "x".repeat(32));
            ReflectionTestUtils.setField(service, "allowedHosts", "127.0.0.1");
            when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                    Robot.builder().robotKey("robot-01")
                            .videoUrl("http://127.0.0.1:"
                                    + upstream.getAddress().getPort() + "/video_feed").build()));
            ByteArrayOutputStream output = new ByteArrayOutputStream();

            try (VideoStreamService.PreparedVideoStream prepared = service.prepare("robot-01")) {
                assertThrows(IOException.class, () -> prepared.transferTo(output,
                        () -> { throw new SecurityException("revoked"); }));
            }
            org.junit.jupiter.api.Assertions.assertEquals(0, output.size());
        } finally {
            upstream.stop(0);
        }
    }
}
