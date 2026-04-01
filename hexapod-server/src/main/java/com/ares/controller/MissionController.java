package com.ares.controller;

import com.ares.domain.entity.Mission;
import com.ares.domain.entity.Robot;
import com.ares.repository.MissionRepository;
import com.ares.repository.RobotRepository;
import com.ares.repository.SensorLogRepository;
import com.ares.repository.SurvivorMarkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/missions")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class MissionController {

    private final MissionRepository missionRepository;
    private final RobotRepository robotRepository;
    private final SensorLogRepository sensorLogRepository;
    private final SurvivorMarkRepository survivorMarkRepository;

    /** 미션 목록 조회 */
    @GetMapping
    public List<Mission> getAllMissions() {
        return missionRepository.findAll();
    }

    /** 특정 미션 상세 (센서 로그 + 생존자 마킹 포함) */
    @GetMapping("/{missionId}")
    public ResponseEntity<?> getMission(@PathVariable Long missionId) {
        return missionRepository.findById(missionId)
                .map(mission -> ResponseEntity.ok(Map.of(
                        "mission", mission,
                        "sensorLogs", sensorLogRepository.findByMissionIdOrderByTimestampAsc(missionId),
                        "survivorMarks", survivorMarkRepository.findByMissionIdOrderByDetectedAtDesc(missionId)
                )))
                .orElse(ResponseEntity.notFound().build());
    }

    /** 미션 시작 */
    @PostMapping("/start")
    public ResponseEntity<?> startMission(@RequestBody Map<String, String> body) {
        String robotKey = body.get("robotId");
        String areaName = body.getOrDefault("areaName", "미지정 구역");

        Robot robot = robotRepository.findByRobotKey(robotKey).orElse(null);
        if (robot == null) {
            return ResponseEntity.badRequest().body("로봇을 찾을 수 없습니다: " + robotKey);
        }

        Mission mission = missionRepository.save(Mission.builder()
                .robot(robot)
                .areaName(areaName)
                .startedAt(LocalDateTime.now())
                .status(Mission.MissionStatus.IN_PROGRESS)
                .build());

        return ResponseEntity.ok(mission);
    }

    /** 미션 종료 */
    @PostMapping("/{missionId}/end")
    public ResponseEntity<?> endMission(@PathVariable Long missionId) {
        return missionRepository.findById(missionId)
                .map(mission -> {
                    mission.setStatus(Mission.MissionStatus.COMPLETED);
                    mission.setEndedAt(LocalDateTime.now());
                    return ResponseEntity.ok(missionRepository.save(mission));
                })
                .orElse(ResponseEntity.notFound().build());
    }
}