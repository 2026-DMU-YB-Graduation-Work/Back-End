package com.ares.service;

import com.ares.domain.dto.RobotStatusSnapshotDto;
import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/** Serializes status changes through the robot DB row so REST and STOMP share one truth. */
@Service
@RequiredArgsConstructor
public class RobotStatusService {

    static final long MAX_ONLINE_AGE_MS = 5_000L;
    static final long MAX_STATUS_AGE_MS = 300_000L;
    static final long MAX_FUTURE_SKEW_MS = 5_000L;
    static final int MAX_REASON_LENGTH = 200;

    private final RobotRepository robotRepository;

    @Transactional(readOnly = true)
    public RobotStatusSnapshotDto snapshot(String robotId) {
        return RobotStatusSnapshotDto.from(robotRepository.findByRobotKey(robotId)
                .orElseThrow(() -> new RobotNotFoundException("존재하지 않는 로봇 Key입니다.")));
    }

    @Transactional
    public UpdateResult applyReportedStatus(
            String robotId,
            Robot.RobotStatus status,
            Boolean hardwareReady,
            String reason,
            long reportedAt,
            LocalDateTime receivedAt) {
        if (status == null || receivedAt == null) {
            throw new IllegalArgumentException("status와 receivedAt이 필요합니다.");
        }
        long receivedEpoch = toEpochMillis(receivedAt);
        long maximumAge = status == Robot.RobotStatus.ONLINE
                ? MAX_ONLINE_AGE_MS : MAX_STATUS_AGE_MS;
        if (reportedAt < receivedEpoch - maximumAge
                || reportedAt > receivedEpoch + MAX_FUTURE_SKEW_MS) {
            throw new IllegalArgumentException("status reportedAt이 허용 범위를 벗어났습니다.");
        }
        if (status == Robot.RobotStatus.ONLINE && !Boolean.TRUE.equals(hardwareReady)) {
            throw new IllegalArgumentException("ONLINE은 hardwareReady=true여야 합니다.");
        }

        Robot robot = lockedRobot(robotId);
        if (robot.getStatusReportedAt() != null && reportedAt <= robot.getStatusReportedAt()) {
            return new UpdateResult(false, RobotStatusSnapshotDto.from(robot));
        }
        robot.setStatus(status);
        robot.setHardwareReady(status == Robot.RobotStatus.ONLINE);
        robot.setStatusReason(normalizeReason(reason));
        robot.setStatusReportedAt(reportedAt);
        robot.setLastSeenAt(receivedAt);
        return new UpdateResult(true, RobotStatusSnapshotDto.from(robotRepository.save(robot)));
    }

    /** Broker LWT has no device timestamp; do not advance the producer ordering watermark. */
    @Transactional
    public RobotStatusSnapshotDto applyOfflineLwt(
            String robotId, String reason, LocalDateTime receivedAt) {
        if (receivedAt == null) throw new IllegalArgumentException("receivedAt이 필요합니다.");
        Robot robot = lockedRobot(robotId);
        robot.setStatus(Robot.RobotStatus.OFFLINE);
        robot.setHardwareReady(false);
        robot.setStatusReason(normalizeReason(reason == null ? "MQTT_LWT" : reason));
        robot.setLastSeenAt(receivedAt);
        return RobotStatusSnapshotDto.from(robotRepository.save(robot));
    }

    /** A fresh Arduino-backed sensor may recover OFFLINE, but never masks a latched ERROR. */
    @Transactional
    public RobotStatusSnapshotDto touchFromFreshSensor(
            String robotId, long measuredAt, LocalDateTime receivedAt) {
        if (receivedAt == null) throw new IllegalArgumentException("receivedAt이 필요합니다.");
        long receivedEpoch = toEpochMillis(receivedAt);
        if (measuredAt < receivedEpoch - MAX_ONLINE_AGE_MS
                || measuredAt > receivedEpoch + MAX_FUTURE_SKEW_MS) {
            throw new IllegalArgumentException("sensor measuredAt이 신선하지 않습니다.");
        }
        Robot robot = lockedRobot(robotId);
        robot.setLastSeenAt(receivedAt);
        if (robot.getStatus() == Robot.RobotStatus.OFFLINE
                && (robot.getStatusReportedAt() == null
                || measuredAt > robot.getStatusReportedAt())) {
            robot.setStatus(Robot.RobotStatus.ONLINE);
            robot.setHardwareReady(true);
            robot.setStatusReason(null);
            robot.setStatusReportedAt(measuredAt);
        }
        return RobotStatusSnapshotDto.from(robotRepository.save(robot));
    }

    /** Persist the timeout state first; callers must broadcast only the returned snapshot. */
    @Transactional
    public Optional<RobotStatusSnapshotDto> markOfflineIfStale(
            String robotId, LocalDateTime cutoff) {
        Robot robot = lockedRobot(robotId);
        if (robot.getStatus() != Robot.RobotStatus.ONLINE
                || robot.getLastSeenAt() == null
                || !robot.getLastSeenAt().isBefore(cutoff)) {
            return Optional.empty();
        }
        robot.setStatus(Robot.RobotStatus.OFFLINE);
        robot.setHardwareReady(false);
        robot.setStatusReason("SENSOR_HEARTBEAT_TIMEOUT");
        return Optional.of(RobotStatusSnapshotDto.from(robotRepository.save(robot)));
    }

    private Robot lockedRobot(String robotId) {
        if (robotId == null || robotId.isBlank()) {
            throw new IllegalArgumentException("robotId가 필요합니다.");
        }
        return robotRepository.findByRobotKeyForUpdate(robotId)
                .orElseThrow(() -> new RobotNotFoundException("존재하지 않는 로봇 Key입니다."));
    }

    private String normalizeReason(String reason) {
        if (reason == null || reason.isBlank()) return null;
        String normalized = reason.trim();
        return normalized.length() <= MAX_REASON_LENGTH
                ? normalized : normalized.substring(0, MAX_REASON_LENGTH);
    }

    private long toEpochMillis(LocalDateTime value) {
        return value.atZone(java.time.ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli();
    }

    public record UpdateResult(boolean accepted, RobotStatusSnapshotDto snapshot) {}
}
