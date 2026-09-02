package com.ares.domain.dto;

import com.ares.domain.entity.Robot;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

/** One DB-proven robot status snapshot shared by REST and STOMP. */
public record RobotStatusSnapshotDto(
        String type,
        String robotId,
        String status,
        boolean hardwareReady,
        String reason,
        Long reportedAt,
        Long receivedAt) {

    private static final ZoneId STORAGE_ZONE = ZoneId.of("Asia/Seoul");

    public static RobotStatusSnapshotDto from(Robot robot) {
        LocalDateTime lastSeenAt = robot.getLastSeenAt();
        return new RobotStatusSnapshotDto(
                "ROBOT_STATUS",
                robot.getRobotKey(),
                robot.getStatus().name(),
                robot.isHardwareReady() && !robot.isMovementInhibited(),
                robot.isMovementInhibited() ? "SAFETY_STOP_REQUIRED" : robot.getStatusReason(),
                robot.getStatusReportedAt(),
                lastSeenAt == null ? null
                        : lastSeenAt.atZone(STORAGE_ZONE).toInstant().toEpochMilli());
    }

    public Map<String, Object> toMessage() {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", type);
        message.put("robotId", robotId);
        message.put("status", status);
        message.put("hardwareReady", hardwareReady);
        if (reason != null) message.put("reason", reason);
        if (reportedAt != null) message.put("reportedAt", reportedAt);
        if (receivedAt != null) message.put("receivedAt", receivedAt);
        return message;
    }
}
