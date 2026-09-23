package com.ares.service;

import com.ares.time.StorageTime;

import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import com.ares.websocket.WebSocketPublisher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.ares.domain.dto.RobotStatusSnapshotDto;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.eq;

class RobotStatusSchedulerTest {

    @Test
    void marksOnlyRobotsOlderThanTheHeartbeatThresholdOffline() {
        RobotRepository robots = mock(RobotRepository.class);
        RobotStatusService statusService = mock(RobotStatusService.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        RobotStatusScheduler scheduler = new RobotStatusScheduler(robots, statusService, webSocket);
        LocalDateTime before = StorageTime.now().minusSeconds(10);
        when(robots.findRobotKeysByStatusAndLastSeenAtBefore(
                eq(Robot.RobotStatus.ONLINE), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of("robot-01"));
        when(statusService.markOfflineIfStale(
                eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenReturn(Optional.of(
                new RobotStatusSnapshotDto("ROBOT_STATUS", "robot-01", "OFFLINE", false,
                        "SENSOR_HEARTBEAT_TIMEOUT", 1L, 2L)));

        scheduler.markStaleRobotsOffline();

        ArgumentCaptor<LocalDateTime> cutoff = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(robots).findRobotKeysByStatusAndLastSeenAtBefore(
                org.mockito.ArgumentMatchers.eq(Robot.RobotStatus.ONLINE),
                cutoff.capture());
        LocalDateTime after = StorageTime.now().minusSeconds(10);
        assertFalse(cutoff.getValue().isBefore(before));
        assertTrue(cutoff.getValue().isBefore(after) || cutoff.getValue().isEqual(after));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> status = ArgumentCaptor.forClass(Map.class);
        verify(webSocket).broadcastRobotStatus(eq("robot-01"), status.capture());
        assertTrue("OFFLINE".equals(status.getValue().get("status")));
    }
}
