package com.ares.service;

import com.ares.domain.entity.Mission;
import com.ares.domain.entity.Zone;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** Attributes device events only when the current assignment covers their measurement time. */
final class AssignmentEventTime {
    private static final ZoneId STORAGE_ZONE = ZoneId.of("Asia/Seoul");

    private AssignmentEventTime() {}

    static boolean covers(Zone zone, Long measuredAt) {
        if (zone.getStatus() != Zone.ZoneStatus.RUNNING
                || zone.getAssignedAt() == null || measuredAt == null
                || zone.getMission() == null
                || zone.getMission().getStatus() != Mission.MissionStatus.IN_PROGRESS) {
            return false;
        }
        LocalDateTime eventTime = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(measuredAt), STORAGE_ZONE);
        return !eventTime.isBefore(zone.getAssignedAt());
    }
}
