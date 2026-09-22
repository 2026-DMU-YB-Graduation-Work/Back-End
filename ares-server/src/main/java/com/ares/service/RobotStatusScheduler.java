package com.ares.service;

import com.ares.time.StorageTime;

import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import com.ares.websocket.WebSocketPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
public class RobotStatusScheduler {

    private final RobotRepository robotRepository;
    private final RobotStatusService robotStatusService;
    private final WebSocketPublisher webSocketPublisher;

    @Scheduled(fixedDelay = 5000)
    public void markStaleRobotsOffline() {
        LocalDateTime cutoff = StorageTime.now().minusSeconds(10);
        for (String robotId : robotRepository.findRobotKeysByStatusAndLastSeenAtBefore(
                Robot.RobotStatus.ONLINE, cutoff)) {
            robotStatusService.markOfflineIfStale(robotId, cutoff).ifPresent(snapshot ->
                    webSocketPublisher.broadcastRobotStatus(robotId, snapshot.toMessage()));
        }
    }
}
