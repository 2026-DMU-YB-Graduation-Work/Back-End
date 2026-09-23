package com.ares.service;

import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RobotStatusServiceTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private RobotRepository robots;
    private RobotStatusService service;
    private Robot robot;

    @BeforeEach
    void setUp() {
        robots = mock(RobotRepository.class);
        service = new RobotStatusService(robots);
        robot = Robot.builder()
                .robotKey("robot-01")
                .status(Robot.RobotStatus.OFFLINE)
                .hardwareReady(false)
                .build();
        when(robots.findByRobotKeyForUpdate("robot-01")).thenReturn(Optional.of(robot));
        when(robots.save(any(Robot.class))).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void acceptsFreshOnlineAndPersistsCoherentSnapshot() {
        long now = System.currentTimeMillis();
        LocalDateTime receivedAt = local(now);

        var result = service.applyReportedStatus("robot-01", Robot.RobotStatus.ONLINE,
                true, null, now - 20, receivedAt);

        assertTrue(result.accepted());
        assertEquals("ONLINE", result.snapshot().status());
        assertTrue(result.snapshot().hardwareReady());
        assertEquals(now - 20, result.snapshot().reportedAt());
        assertEquals(Robot.RobotStatus.ONLINE, robot.getStatus());
        verify(robots).save(robot);
    }

    @Test
    void rejectsRetainedOnlineOlderThanFreshnessWindowWithoutMutation() {
        long now = System.currentTimeMillis();

        assertThrows(IllegalArgumentException.class, () -> service.applyReportedStatus(
                "robot-01", Robot.RobotStatus.ONLINE, true, null,
                now - RobotStatusService.MAX_ONLINE_AGE_MS - 1, local(now)));

        assertEquals(Robot.RobotStatus.OFFLINE, robot.getStatus());
        verify(robots, never()).save(any());
    }

    @Test
    void rejectsReverseDeviceStatusAndReturnsPersistedSnapshot() {
        long now = System.currentTimeMillis();
        robot.setStatus(Robot.RobotStatus.ERROR);
        robot.setStatusReportedAt(now);
        robot.setStatusReason("I2C_TIMEOUT");

        var result = service.applyReportedStatus("robot-01", Robot.RobotStatus.ONLINE,
                true, null, now - 1, local(now));

        assertFalse(result.accepted());
        assertEquals("ERROR", result.snapshot().status());
        assertEquals("I2C_TIMEOUT", result.snapshot().reason());
        verify(robots, never()).save(any());
    }

    @Test
    void lwtFailsClosedWithoutAdvancingProducerWatermark() {
        long now = System.currentTimeMillis();
        robot.setStatus(Robot.RobotStatus.ONLINE);
        robot.setHardwareReady(true);
        robot.setStatusReportedAt(now - 100);

        var snapshot = service.applyOfflineLwt("robot-01", null, local(now));

        assertEquals("OFFLINE", snapshot.status());
        assertFalse(snapshot.hardwareReady());
        assertEquals("MQTT_LWT", snapshot.reason());
        assertEquals(now - 100, snapshot.reportedAt());
    }

    @Test
    void freshSensorRecoversOfflineButNeverMasksError() {
        long now = System.currentTimeMillis();
        var recovered = service.touchFromFreshSensor("robot-01", now - 10, local(now));
        assertEquals("ONLINE", recovered.status());
        assertTrue(recovered.hardwareReady());

        robot.setStatus(Robot.RobotStatus.ERROR);
        robot.setHardwareReady(false);
        robot.setStatusReason("I2C_TIMEOUT");
        var preserved = service.touchFromFreshSensor("robot-01", now + 1, local(now + 1));
        assertEquals("ERROR", preserved.status());
        assertFalse(preserved.hardwareReady());
        assertEquals("I2C_TIMEOUT", preserved.reason());
    }

    @Test
    void heartbeatTimeoutPersistsFailClosedSnapshotBeforeBroadcast() {
        long now = System.currentTimeMillis();
        robot.setStatus(Robot.RobotStatus.ONLINE);
        robot.setHardwareReady(true);
        robot.setStatusReportedAt(now - 20_000);
        robot.setLastSeenAt(local(now - 20_000));

        var snapshot = service.markOfflineIfStale(
                "robot-01", local(now - 10_000)).orElseThrow();

        assertEquals("OFFLINE", snapshot.status());
        assertFalse(snapshot.hardwareReady());
        assertEquals("SENSOR_HEARTBEAT_TIMEOUT", snapshot.reason());
        assertEquals(now - 20_000, snapshot.reportedAt());
        verify(robots).save(robot);
    }

    private LocalDateTime local(long epochMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZONE);
    }
}
