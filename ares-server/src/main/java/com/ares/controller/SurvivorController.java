package com.ares.controller;

import com.ares.domain.entity.SurvivorMark;
import com.ares.repository.SurvivorMarkRepository;
import com.ares.service.ResourceAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Comparator;

@RestController
@RequestMapping("/api/survivors")
@RequiredArgsConstructor
public class SurvivorController {

    private static final Comparator<SurvivorMark> PRIORITY_ORDER = Comparator
            .comparing(SurvivorMark::getPriorityScore, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(SurvivorMark::getDetectedAt, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(SurvivorMark::getId, Comparator.nullsLast(Comparator.naturalOrder()));

    private final SurvivorMarkRepository survivorMarkRepository;
    private final ResourceAccessService resourceAccessService;

    @GetMapping("/mission/{missionId}")
    public List<SurvivorResponse> getSurvivorsByMission(
            @PathVariable Long missionId, Authentication authentication) {
        resourceAccessService.requireMissionAccess(authentication, missionId);
        return survivorMarkRepository.findByMissionIdOrderByDetectedAtDesc(missionId)
                .stream().sorted(PRIORITY_ORDER).map(SurvivorResponse::from).toList();
    }

    @GetMapping
    public List<SurvivorResponse> getAllSurvivors(Authentication authentication) {
        resourceAccessService.requireAdmin(authentication);
        return survivorMarkRepository.findAll().stream().sorted(PRIORITY_ORDER).map(SurvivorResponse::from).toList();
    }

    public record SurvivorResponse(
            Long id,
            Long missionId,
            String robotId,
            Double detectionConfidence,
            LocalDateTime detectedAt,
            Double heading,
            Double posX,
            Double posY,
            String eventId,
            String objectType,
            Boolean estimated,
            String locationSource,
            String positionSource,
            Long positionMeasuredAt,
            Integer frameWidth,
            Integer frameHeight,
            BoundingBoxResponse boundingBox,
            Double priorityScore,
            String priorityStatus,
            String priorityReason,
            String priorityModel,
            EnvironmentResponse environment
    ) {
        static SurvivorResponse from(SurvivorMark mark) {
            Long missionId = mark.getMission() == null ? null : mark.getMission().getId();
            return new SurvivorResponse(
                    mark.getId(), missionId, mark.getRobotId(), mark.getDetectionConfidence(),
                    mark.getDetectedAt(), mark.getHeading(), mark.getPosX(), mark.getPosY(),
                    mark.getEventId(), mark.getObjectType(), mark.getEstimated(), mark.getLocationSource(),
                    mark.getPositionSource(), mark.getPositionMeasuredAt(), mark.getFrameWidth(),
                    mark.getFrameHeight(), BoundingBoxResponse.from(mark),
                    mark.getPriorityScore(), mark.getPriorityScore() == null ? "UNASSESSED" : "SCORED",
                    mark.getPriorityScore() == null
                            ? (mark.getPriorityReason() == null ? "LEGACY_NO_SNAPSHOT" : mark.getPriorityReason())
                            : null,
                    mark.getPriorityModel(), EnvironmentResponse.from(mark)
            );
        }
    }

    public record EnvironmentResponse(Double temperature, Double humidity, Double gasLevel,
                                      String gasUnit, Long measuredAt, Long dhtMeasuredAt) {
        static EnvironmentResponse from(SurvivorMark mark) {
            if (mark.getEnvironmentMeasuredAt() == null) return null;
            return new EnvironmentResponse(mark.getEnvironmentTemperature(), mark.getEnvironmentHumidity(),
                    mark.getEnvironmentGasLevel(), mark.getEnvironmentGasUnit(), mark.getEnvironmentMeasuredAt(),
                    mark.getEnvironmentDhtMeasuredAt());
        }
    }

    public record BoundingBoxResponse(Double x, Double y, Double width, Double height) {
        static BoundingBoxResponse from(SurvivorMark mark) {
            if (mark.getBboxX() == null && mark.getBboxY() == null
                    && mark.getBboxWidth() == null && mark.getBboxHeight() == null) return null;
            return new BoundingBoxResponse(mark.getBboxX(), mark.getBboxY(),
                    mark.getBboxWidth(), mark.getBboxHeight());
        }
    }
}
