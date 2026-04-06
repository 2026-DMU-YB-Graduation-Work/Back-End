package com.ares.controller;

import com.ares.domain.entity.SurvivorMark;
import com.ares.repository.SurvivorMarkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/survivors")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class SurvivorController {

    private final SurvivorMarkRepository survivorMarkRepository;

    /** 미션별 생존자 마킹 목록 */
    @GetMapping("/mission/{missionId}")
    public List<SurvivorMark> getSurvivorsByMission(@PathVariable Long missionId) {
        return survivorMarkRepository.findByMissionIdOrderByDetectedAtDesc(missionId);
    }

    /** 전체 생존자 마킹 */
    @GetMapping
    public List<SurvivorMark> getAllSurvivors() {
        return survivorMarkRepository.findAll();
    }
}