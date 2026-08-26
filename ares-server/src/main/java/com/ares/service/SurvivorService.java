package com.ares.service;

import com.ares.domain.dto.AlertDto;
import com.ares.domain.entity.Mission;
import com.ares.domain.entity.SurvivorMark;
import com.ares.domain.entity.Zone;
import com.ares.repository.SurvivorMarkRepository;
import com.ares.repository.ZoneRepository;
import com.ares.websocket.WebSocketPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
public class SurvivorService {

    private static final Duration DUPLICATE_WINDOW = Duration.ofSeconds(60);
    private static final double DUPLICATE_DISTANCE_METERS = 0.5;

    private final SurvivorMarkRepository survivorMarkRepository;
    private final ZoneRepository zoneRepository;
    private final WebSocketPublisher webSocketPublisher;

    /**
     * 라즈베리파이가 명시적으로 alert 토픽으로 발행한 생존자 감지 이벤트 처리
     */
    @Transactional
    public void mark(AlertDto dto) {
        validateAlert(dto);
        Mission mission = resolveMission(dto);
        if (mission == null) {
            log.warn("진행 중인 미션이 없는 사람 탐지 이벤트 무시 | robotId: {}", dto.getRobotId());
            return;
        }
        dto.setMissionId(mission.getId());
        LocalDateTime detectedAt = toLocalDateTime(dto.getTimestamp());
        if (isDuplicate(dto, detectedAt)) {
            log.info("중복 사람 탐지 이벤트 무시 | robotId: {}", dto.getRobotId());
            return;
        }

        SurvivorMark mark = SurvivorMark.builder()
                .mission(mission)
                .robotId(dto.getRobotId())
                .detectionConfidence(dto.getDetectionConfidence())
                .detectedAt(detectedAt)
                .posX(dto.getPosX())
                .posY(dto.getPosY())
                .heading(dto.getHeading())
                .build();

        survivorMarkRepository.save(mark);

        // 프론트로 즉시 알림
        webSocketPublisher.broadcastAlert(dto);
    }

    private void validateAlert(AlertDto dto) {
        if (dto == null || dto.getRobotId() == null || dto.getRobotId().isBlank()) {
            throw new IllegalArgumentException("robotId가 없는 탐지 이벤트입니다.");
        }
        Double confidence = dto.getDetectionConfidence();
        if (confidence == null || !Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0) {
            throw new IllegalArgumentException("탐지 신뢰도는 0~1의 유한한 값이어야 합니다.");
        }
        long now = System.currentTimeMillis();
        if (dto.getTimestamp() != null
                && (dto.getTimestamp() < now - 300_000L || dto.getTimestamp() > now + 60_000L)) {
            throw new IllegalArgumentException("탐지 timestamp가 허용 범위를 벗어났습니다.");
        }
        requireRange(dto.getPosX(), -10_000.0, 10_000.0, "posX");
        requireRange(dto.getPosY(), -10_000.0, 10_000.0, "posY");
        requireRange(dto.getHeading(), 0.0, 360.0, "heading");
    }

    private void requireRange(Double value, double minimum, double maximum, String field) {
        if (value != null && (!Double.isFinite(value) || value < minimum || value > maximum)) {
            throw new IllegalArgumentException(field + " 값이 허용 범위를 벗어났습니다.");
        }
    }

    private boolean isDuplicate(AlertDto dto, LocalDateTime detectedAt) {
        return survivorMarkRepository.findTopByRobotIdOrderByDetectedAtDesc(dto.getRobotId())
                .filter(previous -> previous.getDetectedAt() != null
                        && previous.getDetectedAt().isAfter(detectedAt.minus(DUPLICATE_WINDOW)))
                .filter(previous -> isNearby(previous, dto))
                .isPresent();
    }

    private boolean isNearby(SurvivorMark previous, AlertDto dto) {
        if (previous.getPosX() == null || previous.getPosY() == null
                || dto.getPosX() == null || dto.getPosY() == null) return true;
        return Math.hypot(previous.getPosX() - dto.getPosX(), previous.getPosY() - dto.getPosY())
                <= DUPLICATE_DISTANCE_METERS;
    }

    private LocalDateTime toLocalDateTime(Long epochMilli) {
        if (epochMilli == null) return LocalDateTime.now();
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMilli), ZoneId.of("Asia/Seoul"));
    }

    private Mission resolveMission(AlertDto dto) {
        if (dto.getRobotId() == null || dto.getRobotId().isBlank()) return null;

        return zoneRepository
                .findTopByRobotIdAndStatusOrderByIdDesc(dto.getRobotId(), Zone.ZoneStatus.RUNNING)
                .map(Zone::getMission)
                .orElse(null);
    }
}
