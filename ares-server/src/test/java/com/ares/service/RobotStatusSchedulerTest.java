package com.ares.service;

import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RobotStatusSchedulerTest {

    @Test
    void marksOnlyRobotsOlderThanTheHeartbeatThresholdOffline() {
        RobotRepository robots = mock(RobotRepository.class);
        RobotStatusScheduler scheduler = new RobotStatusScheduler(robots);
        LocalDateTime before = LocalDateTime.now().minusSeconds(10);

        scheduler.markStaleRobotsOffline();

        ArgumentCaptor<LocalDateTime> cutoff = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(robots).markStaleRobotsOffline(
                org.mockito.ArgumentMatchers.eq(Robot.RobotStatus.ONLINE),
                org.mockito.ArgumentMatchers.eq(Robot.RobotStatus.OFFLINE),
                cutoff.capture());
        LocalDateTime after = LocalDateTime.now().minusSeconds(10);
        assertFalse(cutoff.getValue().isBefore(before));
        assertTrue(cutoff.getValue().isBefore(after) || cutoff.getValue().isEqual(after));
    }
}
