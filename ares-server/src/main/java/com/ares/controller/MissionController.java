package com.ares.controller;

import com.ares.domain.entity.Mission;
import com.ares.domain.entity.Robot;
import com.ares.domain.entity.User;
import com.ares.domain.entity.Zone;
import com.ares.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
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
    private final UserRepository userRepository;
    private final ZoneRepository zoneRepository;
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
                        "zones", mission.getZones(),
                        "sensorLogs", sensorLogRepository.findByMissionIdOrderByTimestampAsc(missionId),
                        "survivorMarks", survivorMarkRepository.findByMissionIdOrderByDetectedAtDesc(missionId)
                )))
                .orElse(ResponseEntity.notFound().build());
    }

    /** 미션 시작 */
    @PostMapping("/start")
    public ResponseEntity<?> startMission(@RequestBody Map<String, Object> body) {
        String robotKey = (String)body.get("robotId");
        Long userId = Long.valueOf(body.get("userId").toString());

        String sido = (String) body.get("sido");
        String sigungu = (String) body.get("sigungu");
        String dong = (String) body.get("dong");
        String description = (String) body.get("description");

        User user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            return ResponseEntity.badRequest().body("유저(관리자)를 찾을 수 없습니다 ID: " + userId);
        }
        Robot robot = null;
        if (robotKey != null && !robotKey.trim().isEmpty()) {
            robot = robotRepository.findByRobotKey(robotKey).orElse(null);
            if (robot == null) {
                return ResponseEntity.badRequest().body("로봇을 찾을 수 없습니다: " + robotKey);
            }
        }

        Mission mission = missionRepository.save(Mission.builder()
                .robot(robot)
                .user(user)
                .sido(sido)
                .sigungu(sigungu)
                .dong(dong)
                .description(description)
                .startedAt(LocalDateTime.now())
                .status(Mission.MissionStatus.IN_PROGRESS)
                .build());

        return ResponseEntity.ok(mission);
    }


    @PostMapping("/{missionId}/zones")
    @Transactional
    public ResponseEntity<?> addZoneToMission(@PathVariable Long missionId, @RequestBody Map<String, String> body) {
        String zoneName = body.get("zoneName");

        return missionRepository.findById(missionId).map(mission -> {
            Zone zone = Zone.builder()
                    .zoneName(zoneName)
                    .build();
            mission.addZone(zone); // 연관관계 편의 메서드로 추가
            missionRepository.save(mission); // CascadeType.ALL로 구역도 같이 저장됨
            return ResponseEntity.ok(zone);
        }).orElse(ResponseEntity.notFound().build());
    }

    @DeleteMapping("/{missionId}/zones/{zoneId}")
    @Transactional
    public ResponseEntity<?> deleteZoneFromMission(@PathVariable Long missionId, @PathVariable Long zoneId) {
        return missionRepository.findById(missionId).map(mission -> {
            mission.getZones().removeIf(zone -> zone.getId().equals(zoneId));
            missionRepository.save(mission);
            return ResponseEntity.ok().body("구역이 삭제되었습니다.");
        }).orElse(ResponseEntity.notFound().build());
    }

    @PatchMapping("/zones/{zoneId}/status")
    @Transactional
    public ResponseEntity<?> updateZoneStatus(@PathVariable Long zoneId, @RequestBody Map<String, String> body) {
        String statusStr = body.get("status"); // READY, RUNNING, COMPLETED

        return zoneRepository.findById(zoneId).map(zone -> {
            zone.setStatus(Zone.ZoneStatus.valueOf(statusStr));
            return ResponseEntity.ok(zoneRepository.save(zone));
        }).orElse(ResponseEntity.notFound().build());
    }

    /** 미션 종료 */
    @PostMapping("/{missionId}/end")
    public ResponseEntity<?> endMission(@PathVariable Long missionId) {
        return missionRepository.findById(missionId)
                .map(mission -> {
                    mission.setStatus(Mission.MissionStatus.COMPLETED);
                    mission.setEndedAt(LocalDateTime.now());
                    mission.getZones().forEach(zone -> zone.setStatus(Zone.ZoneStatus.COMPLETED));
                    return ResponseEntity.ok(missionRepository.save(mission));
                })
                .orElse(ResponseEntity.notFound().build());
    }
}