package com.ares.controller;

import com.ares.time.StorageTime;

import com.ares.domain.entity.Mission;
import com.ares.domain.entity.Robot;
import com.ares.domain.entity.User;
import com.ares.domain.entity.Zone;
import com.ares.domain.entity.SensorLog;
import com.ares.domain.entity.SurvivorMark;
import com.ares.domain.dto.MissionResponseDto;
import com.ares.service.ResourceAccessService;
import com.ares.service.RobotCommandService;
import com.ares.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.beans.factory.annotation.Value;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/missions")
@RequiredArgsConstructor
public class MissionController {

    private final MissionRepository missionRepository;
    private final RobotRepository robotRepository;
    private final UserRepository userRepository;
    private final ZoneRepository zoneRepository;
    private final SensorLogRepository sensorLogRepository;
    private final SurvivorMarkRepository survivorMarkRepository;
    private final ResourceAccessService resourceAccessService;
    private final RobotCommandService robotCommandService;

    @Value("${ares.command.safety-stop-timeout-ms:20000}")
    private long safetyStopTimeoutMillis = 20_000L;

    /** 미션 목록 조회 */
    @GetMapping
    @Transactional(readOnly = true)
    public List<MissionResponseDto> getAllMissions(Authentication authentication) {
        return missionRepository.findAll().stream()
                .filter(mission -> isAdmin(authentication)
                        || mission.getStatus() == Mission.MissionStatus.IN_PROGRESS)
                .map(MissionResponseDto::from).toList();
    }

    @GetMapping("/active-zone")
    public ResponseEntity<?> getActiveZoneByOperatorParam(@RequestParam String operator, Authentication authentication) {
        if (!canAccessOperator(operator, authentication)) return ResponseEntity.status(403).build();
        return buildActiveZoneResponse(operator);
    }

    @GetMapping("/active-zone/{operator}")
    public ResponseEntity<?> getActiveZoneByOperator(@PathVariable String operator, Authentication authentication) {
        if (!canAccessOperator(operator, authentication)) return ResponseEntity.status(403).build();
        return buildActiveZoneResponse(operator);
    }

    /** 특정 미션 상세 (센서 로그 + 생존자 마킹 포함) */
    @GetMapping("/{missionId}")
    @Transactional(readOnly = true)
    public ResponseEntity<?> getMission(@PathVariable Long missionId, Authentication authentication) {
        resourceAccessService.requireMissionAccess(authentication, missionId);
        return missionRepository.findById(missionId)
                .map(mission -> ResponseEntity.ok(new MissionDetailResponse(
                        MissionResponseDto.from(mission),
                        sensorLogRepository.findByMissionIdOrderByTimestampAsc(missionId)
                                .stream().map(SensorLogResponse::from).toList(),
                        survivorMarkRepository.findByMissionIdOrderByDetectedAtDesc(missionId)
                                .stream().map(SurvivorSummary::from).toList()
                )))
                .orElse(ResponseEntity.notFound().build());
    }

    /** 미션 시작 */
    @PostMapping("/start")
    public ResponseEntity<?> startMission(@RequestBody Map<String, Object> body,
                                          @AuthenticationPrincipal String username) {
        if (body == null) {
            return ResponseEntity.badRequest().body("미션 지역과 설명을 모두 입력해주세요.");
        }
        String sido = trimmedStringValue(body.get("sido"));
        String sigungu = trimmedStringValue(body.get("sigungu"));
        String dong = trimmedStringValue(body.get("dong"));
        String description = trimmedStringValue(body.get("description"));

        if (isBlank(sido) || isBlank(sigungu) || isBlank(dong) || isBlank(description)) {
            return ResponseEntity.badRequest().body("미션 지역과 설명을 모두 입력해주세요.");
        }
        if (sido.length() > 255 || sigungu.length() > 255 || dong.length() > 255
                || description.length() > 1000) {
            return ResponseEntity.badRequest().body("지역은 255자, 설명은 1000자 이하로 입력해주세요.");
        }

        User user = username == null ? null : userRepository.findByUsername(username).orElse(null);
        if (user == null) {
            return ResponseEntity.badRequest().body("유저(관리자)를 찾을 수 없습니다.");
        }

        Mission mission = missionRepository.save(Mission.builder()
                .user(user)
                .sido(sido)
                .sigungu(sigungu)
                .dong(dong)
                .description(description)
                .startedAt(StorageTime.now())
                .status(Mission.MissionStatus.IN_PROGRESS)
                .build());

        return ResponseEntity.ok(MissionResponseDto.from(mission));
    }

    @DeleteMapping("/{missionId}")
    @Transactional
    public ResponseEntity<?> deleteMission(@PathVariable Long missionId) {

        return missionRepository.findByIdForUpdate(missionId)
                .map(mission -> {

                    releaseRobotsForZones(zoneRepository.findByMissionIdForUpdate(missionId));
                    sensorLogRepository.deleteByMissionId(missionId);
                    survivorMarkRepository.deleteByMissionId(missionId);
                    missionRepository.delete(mission);

                    return ResponseEntity.ok("미션이 삭제되었습니다.");
                })
                .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/{missionId}/zones")
    @Transactional
    public ResponseEntity<?> addZoneToMission(@PathVariable Long missionId, @RequestBody Map<String, String> body) {
        if (body == null) return ResponseEntity.badRequest().body("구역 이름을 입력해주세요.");
        String rawZoneName = body.get("zoneName");
        if (isBlank(rawZoneName)) return ResponseEntity.badRequest().body("구역 이름을 입력해주세요.");
        String zoneName = rawZoneName.trim();
        if (zoneName.length() > 255) return ResponseEntity.badRequest().body("구역 이름은 255자 이하로 입력해주세요.");

        return missionRepository.findByIdForUpdate(missionId).map(mission -> {
            if (mission.getStatus() != Mission.MissionStatus.IN_PROGRESS) {
                return ResponseEntity.status(409).body("진행 중인 미션에만 구역을 추가할 수 있습니다.");
            }
            Zone zone = Zone.builder()
                    .zoneName(zoneName)
                    .build();
            mission.addZone(zone); // 연관관계 편의 메서드로 추가
            Zone savedZone = zoneRepository.saveAndFlush(zone);
            return ResponseEntity.ok(savedZone);
        }).orElse(ResponseEntity.notFound().build());
    }

    @DeleteMapping("/{missionId}/zones/{zoneId}")
    @Transactional
    public ResponseEntity<?> deleteZoneFromMission(@PathVariable Long missionId, @PathVariable Long zoneId) {
        return missionRepository.findByIdForUpdate(missionId).map(mission -> {
            boolean removed = mission.getZones().removeIf(zone -> {
                if (!zone.getId().equals(zoneId)) {
                    return false;
                }
                releaseRobot(zone.getRobotId());
                return true;
            });
            if (!removed) return ResponseEntity.notFound().build();
            missionRepository.save(mission);
            return ResponseEntity.ok().body("구역이 삭제되었습니다.");
        }).orElse(ResponseEntity.notFound().build());
    }

    @PatchMapping("/zones/{zoneId}/status")
    @Transactional
    public ResponseEntity<?> updateZoneStatus(@PathVariable Long zoneId, @RequestBody Map<String, String> body,
                                              Authentication authentication) {
        if (body == null) return ResponseEntity.badRequest().body("올바르지 않은 구역 상태입니다.");
        String statusStr = body.get("status"); // READY, RUNNING, COMPLETED
        Zone.ZoneStatus status;
        try {
            status = Zone.ZoneStatus.valueOf(statusStr == null ? "" : statusStr.toUpperCase());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body("올바르지 않은 구역 상태입니다.");
        }
        Optional<Zone> result = lockZoneWithMission(zoneId);
        if (result.isEmpty()) return ResponseEntity.notFound().build();
        Zone zone = result.get();
        if (!canAccessZone(zone, authentication)) return ResponseEntity.status(403).build();
        if (status == Zone.ZoneStatus.RUNNING
                && zone.getMission().getStatus() != Mission.MissionStatus.IN_PROGRESS) {
            return ResponseEntity.status(409).body("진행 중인 미션의 구역만 실행할 수 있습니다.");
        }
        if (status == Zone.ZoneStatus.RUNNING && (isBlank(zone.getOperator()) || isBlank(zone.getRobotId()))) {
            return ResponseEntity.badRequest().body("운영자와 로봇이 배정된 구역만 RUNNING 상태가 될 수 있습니다.");
        }
        if (status != Zone.ZoneStatus.RUNNING) {
            releaseRobot(zone.getRobotId());
            archiveAssignment(zone);
            zone.setOperator(null);
            zone.setRobotId(null);
        }
        zone.setStatus(status);
        return ResponseEntity.ok(zoneRepository.save(zone));
    }

    /** 미션 종료 */
    @PostMapping("/{missionId}/end")
    @Transactional
    public ResponseEntity<?> endMission(@PathVariable Long missionId) {
        return missionRepository.findByIdForUpdate(missionId)
                .map(mission -> {
                    if (mission.getStatus() != Mission.MissionStatus.IN_PROGRESS) {
                        return ResponseEntity.status(409).body("진행 중인 미션만 종료할 수 있습니다.");
                    }
                    mission.setStatus(Mission.MissionStatus.COMPLETED);
                    mission.setEndedAt(StorageTime.now());
                    zoneRepository.findByMissionIdForUpdate(missionId).forEach(zone -> {
                        releaseRobot(zone.getRobotId());
                        archiveAssignment(zone);
                        zone.setStatus(Zone.ZoneStatus.COMPLETED);
                        zone.setOperator(null);
                        zone.setRobotId(null);
                    });
                    return ResponseEntity.ok(MissionResponseDto.from(missionRepository.save(mission)));
                })
                .orElse(ResponseEntity.notFound().build());
    }

    @PutMapping("/zones/{zoneId}/assign")
    @Transactional
    public ResponseEntity<?> assignOperatorAndRobot(@PathVariable Long zoneId, @RequestBody Map<String, String> body,
                                                    Authentication authentication) {
        if (body == null) return ResponseEntity.badRequest().body("운영자와 로봇 ID가 필요합니다.");
        String requestedOperator = body.get("operator");
        String robotId = body.get("robotId");
        String operator = isAdmin(authentication) ? requestedOperator
                : authentication == null ? null : authentication.getName();
        if (isBlank(operator) || isBlank(robotId)) {
            return ResponseEntity.badRequest().body("운영자와 로봇 ID가 필요합니다.");
        }
        // All assignment mutations lock the mission first; the shared user row serializes
        // requests for one operator even when the target zones belong to different missions.
        Optional<Mission> lockedMission = lockMissionForZone(zoneId);
        if (lockedMission.isEmpty()) return ResponseEntity.notFound().build();
        Optional<User> operatorUser = userRepository.findByUsernameForUpdate(operator);
        if (operatorUser.isEmpty() || operatorUser.get().getStatus() != User.UserStatus.APPROVED) {
            return ResponseEntity.badRequest().body("승인된 운영자만 구역에 배정할 수 있습니다.");
        }

        Optional<Zone> zoneResult = zoneRepository.findByIdForUpdate(zoneId);
        if (zoneResult.isEmpty()) return ResponseEntity.notFound().build();
        Zone zone = zoneResult.get();
        if (zone.getMission().getStatus() != Mission.MissionStatus.IN_PROGRESS) {
            return ResponseEntity.badRequest().body("진행 중인 미션의 구역만 배정할 수 있습니다.");
        }
        if (zone.getStatus() == Zone.ZoneStatus.COMPLETED) {
            return ResponseEntity.status(409).body("완료된 구역은 다시 배정할 수 없습니다.");
        }
        if (zone.getStatus() == Zone.ZoneStatus.RUNNING
                && !operator.equals(zone.getOperator())) {
            return ResponseEntity.status(409).body("다른 운영자가 탐색 중인 구역입니다.");
        }

        boolean assignedElsewhere = zoneRepository.findActiveAssignmentsForUpdate(
                operator, Zone.ZoneStatus.RUNNING).stream()
                .anyMatch(activeZone -> !activeZone.getId().equals(zoneId));
        if (assignedElsewhere) {
            return ResponseEntity.badRequest().body("이미 다른 구역을 탐색중입니다.");
        }

        Optional<Robot> robotResult = robotRepository.findByRobotKeyForUpdate(robotId);
        if (robotResult.isEmpty()) return ResponseEntity.notFound().build();
        Robot robot = robotResult.get();

        LocalDateTime livenessCutoff = StorageTime.now().minusSeconds(5);
        if (robot.getStatus() != Robot.RobotStatus.ONLINE
                || !robot.isHardwareReady()
                || robot.isMovementInhibited()
                || robot.getLastSeenAt() == null
                || robot.getLastSeenAt().isBefore(livenessCutoff)) {
            return ResponseEntity.status(409)
                    .body("최근 5초 안에 하드웨어 준비가 확인된 온라인 로봇만 배정할 수 있습니다.");
        }

        if (robot.getUsageStatus() == Robot.UsageStatus.IN_USE) {
            if (!robotId.equals(zone.getRobotId())) {
                return ResponseEntity.badRequest()
                        .body("이미 사용중인 로봇입니다.");
            }
        }
        if (zone.getRobotId() != null && !zone.getRobotId().equals(robotId)) {
            releaseRobot(zone.getRobotId());
        }
        boolean sameAssignment = zone.getStatus() == Zone.ZoneStatus.RUNNING
                && operator.equals(zone.getOperator()) && robotId.equals(zone.getRobotId());
        if (!sameAssignment) {
            archiveAssignment(zone);
            zone.setAssignedAt(StorageTime.now());
        }
        zone.setOperator(operator);
        zone.setRobotId(robotId);
        zone.setStatus(Zone.ZoneStatus.RUNNING);
        robot.setUsageStatus(Robot.UsageStatus.IN_USE);
        robotRepository.save(robot);
        return ResponseEntity.ok(zoneRepository.save(zone));
    }

    @PutMapping("/zones/{zoneId}/release")
    @Transactional
    public ResponseEntity<?> releaseZoneAssignment(@PathVariable Long zoneId, Authentication authentication) {
        return lockZoneWithMission(zoneId).map(zone -> {
            if (!canAccessZone(zone, authentication)) return ResponseEntity.status(403).build();
            if (zone.getStatus() != Zone.ZoneStatus.RUNNING) {
                return ResponseEntity.status(409).body("탐색 중인 구역만 배정을 해제할 수 있습니다.");
            }
            releaseRobot(zone.getRobotId());
            archiveAssignment(zone);
            zone.setOperator(null);
            zone.setRobotId(null);
            zone.setStatus(Zone.ZoneStatus.READY); // 대기 상태로 복귀
            return ResponseEntity.ok(zoneRepository.save(zone));
        }).orElse(ResponseEntity.notFound().build());
    }

    private ResponseEntity<?> buildActiveZoneResponse(String operator) {
        Optional<Zone> activeZone = zoneRepository.findTopByOperatorAndStatusOrderByIdDesc(
                operator, Zone.ZoneStatus.RUNNING);

        if (activeZone.isPresent()) {
            Zone zone = activeZone.get();
            Map<String, Object> result = new HashMap<>();

            if (zone.getMission() != null) {
                result.put("missionId", zone.getMission().getId());
            } else {
                result.put("missionId", null);
            }

            result.put("zoneId", zone.getId());
            result.put("robotId", zone.getRobotId());
            return ResponseEntity.ok(result);
        }

        return ResponseEntity.noContent().build();
    }

    @PutMapping("/zones/{zoneId}/complete")
    @Transactional
    public ResponseEntity<?> completeZone(@PathVariable Long zoneId, Authentication authentication) {

        return lockZoneWithMission(zoneId).map(zone -> {
            if (!canAccessZone(zone, authentication)) return ResponseEntity.status(403).build();
            if (zone.getStatus() != Zone.ZoneStatus.RUNNING) {
                return ResponseEntity.status(409).body("탐색 중인 구역만 완료할 수 있습니다.");
            }

            releaseRobot(zone.getRobotId());
            archiveAssignment(zone);

            zone.setStatus(Zone.ZoneStatus.COMPLETED);
            zone.setOperator(null);
            zone.setRobotId(null);

            return ResponseEntity.ok(zoneRepository.save(zone));

        }).orElse(ResponseEntity.notFound().build());
    }

    @PutMapping("/zones/{zoneId}/abort")
    @Transactional
    public ResponseEntity<?> abortZone(@PathVariable Long zoneId, Authentication authentication) {

        return lockZoneWithMission(zoneId).map(zone -> {
            if (!canAccessZone(zone, authentication)) return ResponseEntity.status(403).build();
            if (zone.getStatus() != Zone.ZoneStatus.RUNNING) {
                return ResponseEntity.status(409).body("탐색 중인 구역만 중단할 수 있습니다.");
            }

            releaseRobot(zone.getRobotId());
            archiveAssignment(zone);

            zone.setStatus(Zone.ZoneStatus.ABORTED);
            zone.setOperator(null);
            zone.setRobotId(null);

            return ResponseEntity.ok(zoneRepository.save(zone));

        }).orElse(ResponseEntity.notFound().build());
    }

    private Optional<Mission> lockMissionForZone(Long zoneId) {
        // Read only the FK before locking, so an old managed Mission cannot mask its new status.
        return zoneRepository.findMissionIdById(zoneId)
                .flatMap(missionRepository::findByIdForUpdate);
    }

    private Optional<Zone> lockZoneWithMission(Long zoneId) {
        if (lockMissionForZone(zoneId).isEmpty()) return Optional.empty();
        return zoneRepository.findByIdForUpdate(zoneId);
    }

    private void releaseRobotsForZones(List<Zone> zones) {
        zones.forEach(zone -> releaseRobot(zone.getRobotId()));
    }

    private void releaseRobot(String robotId) {
        if (robotId == null || robotId.isBlank()) {
            return;
        }

        RobotCommandService.StopResult stopResult =
                robotCommandService.emergencyStopAndAwaitApplied(
                        robotId, safetyStopTimeoutMillis);
        if (stopResult != RobotCommandService.StopResult.APPLIED) {
            HttpStatus status = stopResult == RobotCommandService.StopResult.TIMEOUT
                    ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.SERVICE_UNAVAILABLE;
            throw new ResponseStatusException(
                    status,
                    "로봇 STOP이 APPLIED 되지 않아 배정 변경을 취소했습니다: " + stopResult
            );
        }

        robotRepository.findByRobotKey(robotId).ifPresent(robot -> {
            robot.setUsageStatus(Robot.UsageStatus.AVAILABLE);
            robotRepository.save(robot);
        });
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String trimmedStringValue(Object value) {
        return value == null ? null : value.toString().trim();
    }

    private void archiveAssignment(Zone zone) {
        zone.setAssignedAt(null);
        if (!isBlank(zone.getOperator())) zone.setLastOperator(zone.getOperator());
        if (!isBlank(zone.getRobotId())) zone.setLastRobotId(zone.getRobotId());
    }

    private boolean canAccessZone(Zone zone, Authentication authentication) {
        return isAdmin(authentication)
                || (authentication != null && authentication.getName().equals(zone.getOperator()));
    }

    private boolean canAccessOperator(String operator, Authentication authentication) {
        return isAdmin(authentication)
                || (authentication != null && authentication.getName().equals(operator));
    }

    private boolean isAdmin(Authentication authentication) {
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> authority.getAuthority().equals("ROLE_ADMIN"));
    }

    private record MissionDetailResponse(
            MissionResponseDto mission,
            List<SensorLogResponse> sensorLogs,
            List<SurvivorSummary> survivorMarks
    ) {}

    private record SensorLogResponse(
            Long id, Double gasLevel, Integer frontDistance, Double heading, Double speed,
            Double posX, Double posY, Double temperature, Double humidity, LocalDateTime timestamp
    ) {
        static SensorLogResponse from(SensorLog log) {
            return new SensorLogResponse(
                    log.getId(), log.getGasLevel(), log.getFrontDistance(), log.getHeading(), log.getSpeed(),
                    log.getPosX(), log.getPosY(), log.getTemperature(), log.getHumidity(), log.getTimestamp()
            );
        }
    }

    private record SurvivorSummary(
            Long id, Double detectionConfidence, LocalDateTime detectedAt,
            Double heading, Double posX, Double posY
    ) {
        static SurvivorSummary from(SurvivorMark mark) {
            return new SurvivorSummary(
                    mark.getId(), mark.getDetectionConfidence(), mark.getDetectedAt(),
                    mark.getHeading(), mark.getPosX(), mark.getPosY()
            );
        }
    }

}
