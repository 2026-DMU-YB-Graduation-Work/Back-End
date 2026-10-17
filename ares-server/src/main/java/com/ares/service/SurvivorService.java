package com.ares.service;

import com.ares.time.StorageTime;

import com.ares.domain.dto.AlertDto;
import com.ares.domain.entity.Mission;
import com.ares.domain.entity.SurvivorMark;
import com.ares.domain.entity.Zone;
import com.ares.repository.SurvivorMarkRepository;
import com.ares.repository.ZoneRepository;
import com.ares.websocket.WebSocketPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class SurvivorService {

    private static final Duration DUPLICATE_WINDOW = Duration.ofSeconds(60);
    private static final double DUPLICATE_DISTANCE_METERS = 0.5;
    private static final Pattern EVENT_ID_PATTERN = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final Set<String> LOCATION_SOURCES = Set.of(
            "LATEST_SENSOR", "DEAD_RECKONING", "SENSOR", "UNKNOWN", "NONE");

    private final SurvivorMarkRepository survivorMarkRepository;
    private final ZoneRepository zoneRepository;
    private final WebSocketPublisher webSocketPublisher;
    private final SurvivorMarkWriter survivorMarkWriter;
    private final SensorRealtimeStore sensorRealtimeStore;
    private final EnvironmentPriorityCalculator priorityCalculator;

    /**
     * 라즈베리파이가 명시적으로 alert 토픽으로 발행한 생존자 감지 이벤트 처리
     */
    public void mark(AlertDto dto) {
        validateAlert(dto);
        if (dto.getEventId() != null) {
            Optional<SurvivorMark> existing =
                    survivorMarkRepository.findByEventId(dto.getEventId());
            if (existing.isPresent()) {
                acceptExactRetryOrRejectCollision(dto, existing.get());
                // QoS redelivery may follow a committed insert whose first realtime broadcast
                // failed. Re-broadcast exact retries so delivery is at-least-once; clients dedupe
                // by eventId/timestamp.
                webSocketPublisher.broadcastAlert(dto);
                return;
            }
        }
        Zone assignment = resolveAssignment(dto);
        Mission mission = assignment == null ? null : assignment.getMission();
        if (mission == null) {
            log.warn("진행 중인 미션이 없는 사람 탐지 이벤트 저장 | robotId: {}", dto.getRobotId());
        }
        dto.setMissionId(mission == null ? null : mission.getId());
        LocalDateTime detectedAt = toLocalDateTime(dto.getTimestamp());
        // eventId producers use the unique key as their idempotency contract. Applying the
        // legacy time/distance heuristic first could hide a concurrent payload collision before
        // it reaches the unique constraint and exact-retry comparison.
        if (dto.getEventId() == null && isDuplicate(dto, detectedAt)) {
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
                .eventId(dto.getEventId())
                .objectType(dto.getObjectType())
                .estimated(dto.getEstimated() != null ? dto.getEstimated() : dto.getPositionEstimated())
                .locationSource(dto.getLocationSource())
                .positionSource(dto.getPositionSource())
                .positionMeasuredAt(dto.getPositionMeasuredAt())
                .frameWidth(dto.getFrameWidth())
                .frameHeight(dto.getFrameHeight())
                .bboxX(dto.getBoundingBox() == null ? null : dto.getBoundingBox().getX())
                .bboxY(dto.getBoundingBox() == null ? null : dto.getBoundingBox().getY())
                .bboxWidth(dto.getBoundingBox() == null ? null : dto.getBoundingBox().getWidth())
                .bboxHeight(dto.getBoundingBox() == null ? null : dto.getBoundingBox().getHeight())
                .build();

        priorityCalculator.snapshot(mark, sensorRealtimeStore.getForDetection(
                        dto.getRobotId(), dto.getMissionId(), dto.getTimestamp(),
                        dto.getPositionMeasuredAt())
                        .filter(sensor -> assignment != null
                                && AssignmentEventTime.covers(assignment, sensor.getMeasuredAt())
                                && (sensor.getEnvironmentMeasuredAt() == null
                                || AssignmentEventTime.covers(assignment, sensor.getEnvironmentMeasuredAt())))
                        .orElse(null),
                dto.getTimestamp(), System.currentTimeMillis());

        try {
            // insert() commits (or fully rolls back) its independent transaction before
            // returning. Realtime clients therefore never observe an uncommitted alert.
            survivorMarkWriter.insert(mark);
        } catch (DataIntegrityViolationException exception) {
            if (dto.getEventId() == null) throw exception;
            Optional<SurvivorMark> winner =
                    survivorMarkRepository.findByEventId(dto.getEventId());
            if (winner.isEmpty()) throw exception;
            acceptExactRetryOrRejectCollision(dto, winner.get());
            webSocketPublisher.broadcastAlert(dto);
            return;
        }
        webSocketPublisher.broadcastAlert(dto);
    }

    private void acceptExactRetryOrRejectCollision(AlertDto dto, SurvivorMark stored) {
        if (!isExactRetry(dto, stored)) {
            throw new IllegalArgumentException(
                    "eventId가 다른 탐지 payload에 이미 사용되었습니다: " + dto.getEventId());
        }
        log.info("동일 사람 탐지 eventId 재전달 무시 | eventId: {}", dto.getEventId());
        dto.setMissionId(stored.getMission() == null ? null : stored.getMission().getId());
    }

    private boolean isExactRetry(AlertDto dto, SurvivorMark stored) {
        AlertDto.BoundingBox box = dto.getBoundingBox();
        Boolean estimated = dto.getEstimated() != null
                ? dto.getEstimated() : dto.getPositionEstimated();
        return Objects.equals(stored.getEventId(), dto.getEventId())
                && Objects.equals(stored.getRobotId(), dto.getRobotId())
                && Objects.equals(stored.getDetectedAt(), toLocalDateTime(dto.getTimestamp()))
                && Objects.equals(stored.getObjectType(), dto.getObjectType())
                && Objects.equals(stored.getDetectionConfidence(), dto.getDetectionConfidence())
                && Objects.equals(stored.getPosX(), dto.getPosX())
                && Objects.equals(stored.getPosY(), dto.getPosY())
                && Objects.equals(stored.getHeading(), dto.getHeading())
                && Objects.equals(stored.getEstimated(), estimated)
                && Objects.equals(stored.getLocationSource(), dto.getLocationSource())
                && Objects.equals(stored.getPositionSource(), dto.getPositionSource())
                && Objects.equals(stored.getPositionMeasuredAt(), dto.getPositionMeasuredAt())
                && Objects.equals(stored.getFrameWidth(), dto.getFrameWidth())
                && Objects.equals(stored.getFrameHeight(), dto.getFrameHeight())
                && Objects.equals(stored.getBboxX(), box == null ? null : box.getX())
                && Objects.equals(stored.getBboxY(), box == null ? null : box.getY())
                && Objects.equals(stored.getBboxWidth(), box == null ? null : box.getWidth())
                && Objects.equals(stored.getBboxHeight(), box == null ? null : box.getHeight());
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
        if (dto.getTimestamp() == null) {
            throw new IllegalArgumentException("탐지 timestamp가 없습니다.");
        }
        if (dto.getTimestamp() < now - 300_000L || dto.getTimestamp() > now + 60_000L) {
            throw new IllegalArgumentException("탐지 timestamp가 허용 범위를 벗어났습니다.");
        }
        requireRange(dto.getPosX(), -10_000.0, 10_000.0, "posX");
        requireRange(dto.getPosY(), -10_000.0, 10_000.0, "posY");
        requireRange(dto.getHeading(), 0.0, 360.0, "heading");
        if (dto.getEventId() != null && !EVENT_ID_PATTERN.matcher(dto.getEventId()).matches()) {
            throw new IllegalArgumentException("eventId 형식이 올바르지 않습니다.");
        }
        if (dto.getObjectType() != null && !"person".equals(dto.getObjectType())) {
            throw new IllegalArgumentException("objectType은 person이어야 합니다.");
        }
        if (dto.getDetectedAt() != null) {
            try {
                long detectedAt = java.time.Instant.parse(dto.getDetectedAt()).toEpochMilli();
                if (Math.abs(detectedAt - dto.getTimestamp()) > 1_000L) {
                    throw new IllegalArgumentException("detectedAt과 timestamp가 일치하지 않습니다.");
                }
            } catch (java.time.format.DateTimeParseException e) {
                throw new IllegalArgumentException("detectedAt은 ISO-8601 형식이어야 합니다.");
            }
        }
        if (dto.getEstimated() != null && dto.getPositionEstimated() != null
                && !dto.getEstimated().equals(dto.getPositionEstimated())) {
            throw new IllegalArgumentException("위치 추정 여부 필드가 일치하지 않습니다.");
        }
        if (dto.getLocationSource() != null && !LOCATION_SOURCES.contains(dto.getLocationSource())) {
            throw new IllegalArgumentException("locationSource가 올바르지 않습니다.");
        }
        if (dto.getPositionSource() != null
                && (dto.getPositionSource().isBlank() || dto.getPositionSource().length() > 64
                || !dto.getPositionSource().matches("[A-Z0-9_:-]+"))) {
            throw new IllegalArgumentException("positionSource가 올바르지 않습니다.");
        }
        if (dto.getPositionMeasuredAt() != null
                && (dto.getPositionMeasuredAt() < 0
                || dto.getPositionMeasuredAt() > dto.getTimestamp() + 60_000L)) {
            throw new IllegalArgumentException("positionMeasuredAt이 올바르지 않습니다.");
        }
        if (dto.getFrameWidth() != null && (dto.getFrameWidth() < 1 || dto.getFrameWidth() > 16_384)
                || dto.getFrameHeight() != null
                && (dto.getFrameHeight() < 1 || dto.getFrameHeight() > 16_384)) {
            throw new IllegalArgumentException("탐지 프레임 크기가 허용 범위를 벗어났습니다.");
        }
        if (dto.getBoundingBox() != null) {
            if (dto.getBoundingBox().getX() == null || dto.getBoundingBox().getY() == null
                    || dto.getBoundingBox().getWidth() == null
                    || dto.getBoundingBox().getHeight() == null) {
                throw new IllegalArgumentException("boundingBox 필드가 불완전합니다.");
            }
            requireRange(dto.getBoundingBox().getX(), 0.0, 100_000.0, "boundingBox.x");
            requireRange(dto.getBoundingBox().getY(), 0.0, 100_000.0, "boundingBox.y");
            requireRange(dto.getBoundingBox().getWidth(), 0.0, 100_000.0, "boundingBox.width");
            requireRange(dto.getBoundingBox().getHeight(), 0.0, 100_000.0, "boundingBox.height");
            if (dto.getFrameWidth() != null
                    && dto.getBoundingBox().getX() + dto.getBoundingBox().getWidth() > dto.getFrameWidth()
                    || dto.getFrameHeight() != null
                    && dto.getBoundingBox().getY() + dto.getBoundingBox().getHeight() > dto.getFrameHeight()) {
                throw new IllegalArgumentException("boundingBox가 탐지 프레임 범위를 벗어났습니다.");
            }
        }
    }

    private void requireRange(Double value, double minimum, double maximum, String field) {
        if (value != null && (!Double.isFinite(value) || value < minimum || value > maximum)) {
            throw new IllegalArgumentException(field + " 값이 허용 범위를 벗어났습니다.");
        }
    }

    private boolean isDuplicate(AlertDto dto, LocalDateTime detectedAt) {
        return survivorMarkRepository.findTopByRobotIdOrderByDetectedAtDesc(dto.getRobotId())
                .filter(previous -> Objects.equals(dto.getMissionId(),
                        previous.getMission() == null ? null : previous.getMission().getId()))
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
        if (epochMilli == null) return StorageTime.now();
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMilli), ZoneId.of("Asia/Seoul"));
    }

    private Zone resolveAssignment(AlertDto dto) {
        if (dto.getRobotId() == null || dto.getRobotId().isBlank()) return null;

        return zoneRepository
                .findTopByRobotIdAndStatusOrderByIdDesc(dto.getRobotId(), Zone.ZoneStatus.RUNNING)
                .filter(zone -> AssignmentEventTime.covers(zone, dto.getTimestamp()))
                .filter(zone -> dto.getPositionMeasuredAt() == null
                        || AssignmentEventTime.covers(zone, dto.getPositionMeasuredAt()))
                .orElse(null);
    }
}
