package com.ares.controller;

import com.ares.domain.entity.SurvivorMark;
import com.ares.repository.SurvivorMarkRepository;
import com.ares.service.ResourceAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/survivors")
@RequiredArgsConstructor
public class SurvivorController {

    private final SurvivorMarkRepository survivorMarkRepository;
    private final ResourceAccessService resourceAccessService;

    @GetMapping("/mission/{missionId}")
    public List<SurvivorResponse> getSurvivorsByMission(
            @PathVariable Long missionId, Authentication authentication) {
        resourceAccessService.requireMissionAccess(authentication, missionId);
        return survivorMarkRepository.findByMissionIdOrderByDetectedAtDesc(missionId)
                .stream().map(SurvivorResponse::from).toList();
    }

    @GetMapping
    public List<SurvivorResponse> getAllSurvivors(Authentication authentication) {
        resourceAccessService.requireAdmin(authentication);
        return survivorMarkRepository.findAll().stream().map(SurvivorResponse::from).toList();
    }

    public record SurvivorResponse(
            Long id,
            Long missionId,
            String robotId,
            Double detectionConfidence,
            LocalDateTime detectedAt,
            Double heading,
            Double posX,
            Double posY
    ) {
        static SurvivorResponse from(SurvivorMark mark) {
            Long missionId = mark.getMission() == null ? null : mark.getMission().getId();
            return new SurvivorResponse(
                    mark.getId(), missionId, mark.getRobotId(), mark.getDetectionConfidence(),
                    mark.getDetectedAt(), mark.getHeading(), mark.getPosX(), mark.getPosY()
            );
        }
    }
}
