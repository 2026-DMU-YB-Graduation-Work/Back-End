package com.ares.service;

import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Persists the movement interlock independently so a process restart cannot clear a failed STOP. */
@Service
@RequiredArgsConstructor
public class RobotSafetyService {

    private final RobotRepository robotRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void inhibitMovement(String robotId) {
        Robot robot = lockedRobot(robotId);
        robot.setMovementInhibited(true);
        robotRepository.saveAndFlush(robot);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void clearMovementInhibit(String robotId) {
        Robot robot = lockedRobot(robotId);
        robot.setMovementInhibited(false);
        robotRepository.saveAndFlush(robot);
    }

    private Robot lockedRobot(String robotId) {
        return robotRepository.findByRobotKeyForUpdate(robotId)
                .orElseThrow(() -> new RobotNotFoundException("존재하지 않는 로봇 Key입니다."));
    }
}
