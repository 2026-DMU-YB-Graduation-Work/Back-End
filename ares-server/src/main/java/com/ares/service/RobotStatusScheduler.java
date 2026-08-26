package com.ares.service;

import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Component
@RequiredArgsConstructor
public class RobotStatusScheduler {

    private final RobotRepository robotRepository;

    @Scheduled(fixedDelay = 5000)
    @Transactional
    public void markStaleRobotsOffline() {
        LocalDateTime cutoff = LocalDateTime.now().minusSeconds(10);
        robotRepository.markStaleRobotsOffline(
                Robot.RobotStatus.ONLINE,
                Robot.RobotStatus.OFFLINE,
                cutoff);
    }
}
