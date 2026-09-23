package com.ares.service;

import com.ares.controller.RobotCommandController;
import com.ares.domain.entity.Robot;
import com.ares.domain.entity.Zone;
import com.ares.mqtt.MqttSubscriber;
import com.ares.repository.RobotRepository;
import com.ares.repository.ZoneRepository;
import com.ares.websocket.WebSocketPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real MQTT/status/scheduler boundaries must not depend on the host timezone. */
@ResourceLock("java.util.TimeZone.default")
class StorageTimeRegressionTest {
    private TimeZone original;
    private final RobotRepository robots = mock(RobotRepository.class);
    private final WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
    private final RobotStatusService statuses = new RobotStatusService(robots);

    @BeforeEach
    void useUtcHost() {
        original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @AfterEach
    void restoreHostTimezone() {
        TimeZone.setDefault(original);
    }

    private Robot register(Robot.RobotStatus status, long seenAt) {
        Robot robot = Robot.builder().robotKey("robot-01").status(status)
                .hardwareReady(status == Robot.RobotStatus.ONLINE)
                .lastSeenAt(LocalDateTime.ofInstant(Instant.ofEpochMilli(seenAt),
                        ZoneId.of("Asia/Seoul"))).build();
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(robot));
        when(robots.findByRobotKeyForUpdate("robot-01")).thenReturn(Optional.of(robot));
        when(robots.save(robot)).thenReturn(robot);
        return robot;
    }

    private void deliver(String topic, String payload) {
        new MqttSubscriber(new ObjectMapper(), mock(SensorService.class),
                mock(SurvivorService.class), robots, webSocket,
                mock(RobotCommandService.class), statuses)
                .handleMessage(MessageBuilder.withPayload(payload)
                        .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/" + topic)
                        .build());
    }

    @Test
    void freshOnlineMessageIsAcceptedAndReceiptEpochIsCorrectOnUtcHost() {
        long before = System.currentTimeMillis();
        Robot robot = register(Robot.RobotStatus.OFFLINE, before - 20_000);
        deliver("status", "{\"status\":\"ONLINE\",\"hardwareReady\":true,\"reportedAt\":" + before + "}");
        assertEquals(Robot.RobotStatus.ONLINE, robot.getStatus());
        long receivedAt = statuses.snapshot("robot-01").receivedAt();
        assertTrue(receivedAt >= before && receivedAt <= System.currentTimeMillis());
        verify(webSocket).broadcastRobotStatus(eq("robot-01"), argThat(message ->
                "ONLINE".equals(message.get("status"))));
    }

    @Test
    void freshSensorRecoversOfflineRobotOnUtcHost() {
        long before = System.currentTimeMillis();
        Robot robot = register(Robot.RobotStatus.OFFLINE, before - 20_000);
        deliver("sensors", "{\"robotId\":\"robot-01\",\"timestamp\":" + before + "}");
        assertEquals(Robot.RobotStatus.ONLINE, robot.getStatus());
        assertTrue(robot.isHardwareReady());
        assertTrue(statuses.snapshot("robot-01").receivedAt() >= before);
    }

    @Test
    void schedulerExpiresStaleRobotUsingStorageTimezoneOnUtcHost() {
        Robot stale = register(Robot.RobotStatus.ONLINE, System.currentTimeMillis() - 20_000);
        // Emulate the database timestamp predicate rather than always returning a robot.
        when(robots.findRobotKeysByStatusAndLastSeenAtBefore(eq(Robot.RobotStatus.ONLINE), any()))
                .thenAnswer(invocation -> stale.getLastSeenAt().isBefore(invocation.getArgument(1))
                        ? List.of("robot-01") : List.of());
        new RobotStatusScheduler(robots, statuses, webSocket).markStaleRobotsOffline();
        assertEquals(Robot.RobotStatus.OFFLINE, stale.getStatus());
        assertFalse(stale.isHardwareReady());
    }

    @Test
    void movementRejectsStaleSeoulHeartbeatOnUtcHost() {
        register(Robot.RobotStatus.ONLINE, System.currentTimeMillis() - 20_000);
        ZoneRepository zones = mock(ZoneRepository.class);
        when(zones.existsByRobotIdAndOperatorAndStatus("robot-01", "operator1", Zone.ZoneStatus.RUNNING))
                .thenReturn(true);
        RobotCommandService commands = mock(RobotCommandService.class);
        RobotCommandController controller = new RobotCommandController(
                commands, robots, zones, new RobotControlLeaseService());
        var auth = new UsernamePasswordAuthenticationToken("operator1", null,
                List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        var response = controller.sendMoveCommand("robot-01", Map.of("gait", "WALK",
                "issuedAt", System.currentTimeMillis(), "controlSession", "utc-regression"), auth);
        assertEquals(409, response.getStatusCode().value());
        verifyNoInteractions(commands);
    }
}
