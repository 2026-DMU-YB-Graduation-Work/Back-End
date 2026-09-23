package com.ares.domain.dto;

import com.ares.domain.entity.Mission;
import com.ares.domain.entity.Zone;

import java.time.LocalDateTime;
import java.util.List;

public record MissionResponseDto(
        Long id,
        String sido,
        String sigungu,
        String dong,
        String description,
        LocalDateTime startedAt,
        LocalDateTime endedAt,
        Mission.MissionStatus status,
        List<ZoneResponse> zones
) {
    public static MissionResponseDto from(Mission mission) {
        return new MissionResponseDto(
                mission.getId(), mission.getSido(), mission.getSigungu(), mission.getDong(),
                mission.getDescription(), mission.getStartedAt(), mission.getEndedAt(), mission.getStatus(),
                mission.getZones().stream().map(ZoneResponse::from).toList()
        );
    }

    public record ZoneResponse(
            Long id,
            String zoneName,
            String operator,
            String robotId,
            String lastOperator,
            String lastRobotId,
            Zone.ZoneStatus status
    ) {
        static ZoneResponse from(Zone zone) {
            return new ZoneResponse(
                    zone.getId(), zone.getZoneName(), zone.getOperator(), zone.getRobotId(),
                    zone.getLastOperator(), zone.getLastRobotId(), zone.getStatus()
            );
        }
    }
}
