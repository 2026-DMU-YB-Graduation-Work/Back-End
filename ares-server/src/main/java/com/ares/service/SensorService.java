package com.ares.service;

import com.ares.domain.dto.SensorBroadcastDto;
import com.ares.domain.dto.SensorDataDto;
import com.ares.domain.entity.Mission;
import com.ares.domain.entity.SensorLog;
import com.ares.domain.entity.Zone;
import com.ares.repository.SensorLogRepository;
import com.ares.repository.ZoneRepository;
import com.ares.websocket.WebSocketPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class SensorService {

    private static final int OBSTACLE_WARN_CM = 20;
    private static final Set<String> POSTURE_STATES = Set.of(
            "ACTIVE", "CALIBRATING", "STALE", "FAULT",
            "INVALID", "DISABLED", "DEGRADED");
    private static final Set<String> COMPENSATION_STATES = Set.of(
            "DISABLED", "ACTIVE", "STALE", "INVALID", "DEGRADED");

    private final SensorLogRepository sensorLogRepository;
    private final ZoneRepository zoneRepository;
    private final WebSocketPublisher webSocketPublisher;
    private final SensorRealtimeStore realtimeStore;

    @Transactional
    public boolean process(SensorDataDto dto) {
        validate(dto);
        Mission mission = resolveMission(dto);
        dto.setMissionId(mission == null ? null : mission.getId());

        SensorBroadcastDto broadcastDto = toBroadcastDto(dto);
        if (!realtimeStore.isNewerThanLatest(dto.getRobotId(), dto.getTimestamp())) {
            log.debug("역순 또는 중복 센서 telemetry 폐기 | robotId: {} | measuredAt: {}",
                    dto.getRobotId(), dto.getTimestamp());
            return false;
        }

        // 배정되지 않은 로봇의 유휴 센서는 실시간 상태만 갱신하고 DB 이력은 쌓지 않는다.
        if (mission == null) {
            return publishRealtime(broadcastDto);
        }

        SensorLog sensorLog = toEntity(dto, mission);
        if (sensorLogRepository.existsByRobotIdAndTimestamp(
                sensorLog.getRobotId(), sensorLog.getTimestamp())) {
            log.debug("이미 저장된 센서 telemetry 폐기 | robotId: {} | measuredAt: {}",
                    dto.getRobotId(), dto.getTimestamp());
            return false;
        }
        // Flush before registering publication. A failed insert must not advance the
        // in-memory watermark, otherwise the broker's QoS retry would be discarded.
        sensorLogRepository.saveAndFlush(sensorLog);
        publishAfterCommit(broadcastDto);
        return true;
    }

    private void publishAfterCommit(SensorBroadcastDto broadcastDto) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            publishRealtime(broadcastDto);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        publishRealtime(broadcastDto);
                    }
                });
    }

    private boolean publishRealtime(SensorBroadcastDto broadcastDto) {
        if (!realtimeStore.update(broadcastDto)) return false;
        webSocketPublisher.broadcastSensor(broadcastDto);
        return true;
    }

    private void validate(SensorDataDto dto) {
        if (dto == null || dto.getRobotId() == null || dto.getRobotId().isBlank()) {
            throw new IllegalArgumentException("robotId가 없는 센서 데이터입니다.");
        }
        if (dto.getTimestamp() == null) {
            throw new IllegalArgumentException("센서 timestamp가 없습니다.");
        }
        long now = System.currentTimeMillis();
        if (dto.getTimestamp() < now - 300_000L || dto.getTimestamp() > now + 60_000L) {
            throw new IllegalArgumentException("센서 timestamp가 허용 범위를 벗어났습니다.");
        }
        if (dto.getDistance() != null && dto.getDistance().getFront() != null
                && (dto.getDistance().getFront() < 0 || dto.getDistance().getFront() > 100_000)) {
            throw new IllegalArgumentException("거리 센서 값이 허용 범위를 벗어났습니다.");
        }
        if (dto.getEnvironment() != null) {
            requireRange(dto.getEnvironment().getTemperature(), -50.0, 100.0, "temperature");
            requireRange(dto.getEnvironment().getHumidity(), 0.0, 100.0, "humidity");
            requireLongRange(dto.getEnvironment().getSampleAgeMs(), 0L, 300_000L,
                    "environment.sampleAgeMs");
        }
        if (dto.getGas() != null) {
            requireRange(dto.getGas().getLevel(), 0.0,
                    "adc".equalsIgnoreCase(dto.getGas().getUnit()) ? 1023.0 : 1_000_000.0, "gas");
        }
        if (dto.getGyro() != null) {
            requireRange(dto.getGyro().getGyroX(), -2_000.0, 2_000.0, "gyroX");
            requireRange(dto.getGyro().getGyroY(), -2_000.0, 2_000.0, "gyroY");
            requireRange(dto.getGyro().getGyroZ(), -2_000.0, 2_000.0, "gyroZ");
            requireRange(dto.getGyro().getAccelX(), -200.0, 200.0, "accelX");
            requireRange(dto.getGyro().getAccelY(), -200.0, 200.0, "accelY");
            requireRange(dto.getGyro().getAccelZ(), -200.0, 200.0, "accelZ");
            requireRange(dto.getGyro().getSpeed(), 0.0, 5.0, "speed");
        }
        if (dto.getPosture() != null) {
            SensorDataDto.PosturePayload posture = dto.getPosture();
            requireRange(posture.getRoll(), -180.0, 180.0, "posture.roll");
            requireRange(posture.getPitch(), -180.0, 180.0, "posture.pitch");
            if (Boolean.FALSE.equals(posture.getImuEnabled())) {
                requireRange(posture.getSampleRateHz(), 0.0, 0.0,
                        "posture.sampleRateHz");
            } else {
                requireRange(posture.getSampleRateHz(), 1.0, 1_000.0,
                        "posture.sampleRateHz");
            }
            requireLongRange(posture.getSampleAgeMs(), 0L, 300_000L, "posture.sampleAgeMs");
            requireLongRange(posture.getSequence(), 0L, 0xffff_ffffL, "posture.sequence");
            if (posture.getConsecutiveFailures() != null
                    && (posture.getConsecutiveFailures() < 0
                    || posture.getConsecutiveFailures() > 1_000_000)) {
                throw new IllegalArgumentException(
                        "posture.consecutiveFailures 값이 허용 범위를 벗어났습니다.");
            }
            if (posture.getState() != null && !POSTURE_STATES.contains(posture.getState())) {
                throw new IllegalArgumentException("지원하지 않는 posture.state입니다.");
            }
            validateImuSnapshot(posture);
            if (posture.getCompensationState() != null
                    && !COMPENSATION_STATES.contains(posture.getCompensationState())) {
                throw new IllegalArgumentException(
                        "지원하지 않는 posture.compensationState입니다.");
            }
            requireRange(posture.getCompensationScale(), 0.0, 1.0,
                    "posture.compensationScale");
            requireRange(posture.getAppliedRoll(), -3.0, 3.0,
                    "posture.appliedRoll");
            requireRange(posture.getAppliedPitch(), -3.0, 3.0,
                    "posture.appliedPitch");
            validateCompensationSnapshot(posture);
        }
        if (dto.getPosition() != null) {
            requireRange(dto.getPosition().getPosX(), -10_000.0, 10_000.0, "posX");
            requireRange(dto.getPosition().getPosY(), -10_000.0, 10_000.0, "posY");
            requireRange(dto.getPosition().getHeading(), 0.0, 360.0, "heading");
        }
    }

    private void validateCompensationSnapshot(SensorDataDto.PosturePayload posture) {
        boolean anyPresent = posture.getCompensationEnabled() != null
                || posture.getCompensationState() != null
                || posture.getCompensationScale() != null
                || posture.getAppliedRoll() != null
                || posture.getAppliedPitch() != null;
        if (!anyPresent) return; // Backward-compatible telemetry without compensation.

        boolean allPresent = posture.getCompensationEnabled() != null
                && posture.getCompensationState() != null
                && posture.getCompensationScale() != null
                && posture.getAppliedRoll() != null
                && posture.getAppliedPitch() != null;
        if (!allPresent) {
            throw new IllegalArgumentException("자세 보정 snapshot 필드가 불완전합니다.");
        }

        if (!posture.getCompensationEnabled()) {
            if (!"DISABLED".equals(posture.getCompensationState())
                    || posture.getCompensationScale() != 0.0
                    || posture.getAppliedRoll() != 0.0
                    || posture.getAppliedPitch() != 0.0) {
                throw new IllegalArgumentException(
                        "비활성 자세 보정 snapshot은 DISABLED와 0 보정값이어야 합니다.");
            }
        } else if ("DISABLED".equals(posture.getCompensationState())) {
            throw new IllegalArgumentException(
                    "활성 자세 보정 snapshot은 DISABLED 상태일 수 없습니다.");
        }
        // INVALID may intentionally retain the last ACK-proven non-zero
        // correction because the PCA9685 keeps the last accepted PWM frame.
    }

    private void validateImuSnapshot(SensorDataDto.PosturePayload posture) {
        if (Boolean.FALSE.equals(posture.getImuEnabled())) {
            if (!"DISABLED".equals(posture.getState())
                    || posture.getRoll() != null || posture.getPitch() != null
                    || (posture.getSampleRateHz() != null
                    && posture.getSampleRateHz() != 0.0)) {
                throw new IllegalArgumentException(
                        "비활성 IMU snapshot은 DISABLED, null 각도, 0 Hz여야 합니다.");
            }
        } else if (Boolean.TRUE.equals(posture.getImuEnabled())
                && "DISABLED".equals(posture.getState())) {
            throw new IllegalArgumentException(
                    "활성 IMU snapshot은 DISABLED 상태일 수 없습니다.");
        }
    }

    private void requireRange(Double value, double minimum, double maximum, String field) {
        if (value != null && (!Double.isFinite(value) || value < minimum || value > maximum)) {
            throw new IllegalArgumentException(field + " 값이 허용 범위를 벗어났습니다.");
        }
    }

    private void requireLongRange(Long value, long minimum, long maximum, String field) {
        if (value != null && (value < minimum || value > maximum)) {
            throw new IllegalArgumentException(field + " 값이 허용 범위를 벗어났습니다.");
        }
    }

    private Mission resolveMission(SensorDataDto dto) {
        if (dto.getRobotId() != null && !dto.getRobotId().isBlank()) {
            return zoneRepository
                    .findTopByRobotIdAndStatusOrderByIdDesc(dto.getRobotId(), Zone.ZoneStatus.RUNNING)
                    .filter(zone -> AssignmentEventTime.covers(zone, dto.getTimestamp()))
                    .map(Zone::getMission)
                    .orElse(null);
        }
        return null;
    }

    private SensorLog toEntity(SensorDataDto dto, Mission mission) {
        LocalDateTime ts = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(dto.getTimestamp()), ZoneId.of("Asia/Seoul"));

        return SensorLog.builder()
                .mission(mission)
                .robotId(dto.getRobotId())
                .timestamp(ts)
                // Raspberry Pi가 계산한 명령 기반 상대좌표를 미션 이력으로 저장한다.
                .frontDistance(getFrontDistanceCm(dto))
                .posX(dto.getPosition() != null ? dto.getPosition().getPosX() : null)
                .posY(dto.getPosition() != null ? dto.getPosition().getPosY() : null)
                .heading(dto.getPosition() != null ? dto.getPosition().getHeading() : null)
                .speed(dto.getGyro() != null ? dto.getGyro().getSpeed() : null)
                .gasLevel(dto.getGas() != null ? dto.getGas().getLevel() : null)
                .temperature(dto.getEnvironment() != null ? dto.getEnvironment().getTemperature() : null)
                .humidity(dto.getEnvironment() != null ? dto.getEnvironment().getHumidity() : null)
                .build();
    }

    private SensorBroadcastDto toBroadcastDto(SensorDataDto dto) {
        Integer frontDist = getFrontDistanceCm(dto);
        long receivedAt = System.currentTimeMillis();
        long measuredAt = dto.getTimestamp();
        LocalDateTime measuredTimestamp = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(measuredAt), ZoneId.of("Asia/Seoul"));

        return SensorBroadcastDto.builder()
                .robotId(dto.getRobotId())
                .missionId(dto.getMissionId())
                .timestamp(measuredTimestamp)
                .measuredAt(measuredAt)
                .receivedAt(receivedAt)
                .environmentMeasuredAt(dto.getEnvironment() != null
                        && dto.getEnvironment().getTemperature() != null
                        && dto.getEnvironment().getHumidity() != null
                        && dto.getEnvironment().getSampleAgeMs() != null
                        ? measuredAt - dto.getEnvironment().getSampleAgeMs() : null)
                .gyroX(dto.getGyro() != null ? dto.getGyro().getGyroX() : null)
                .gyroY(dto.getGyro() != null ? dto.getGyro().getGyroY() : null)
                .gyroZ(dto.getGyro() != null ? dto.getGyro().getGyroZ() : null)
                .accelX(dto.getGyro() != null ? dto.getGyro().getAccelX() : null)
                .accelY(dto.getGyro() != null ? dto.getGyro().getAccelY() : null)
                .accelZ(dto.getGyro() != null ? dto.getGyro().getAccelZ() : null)
                .speed(dto.getGyro() != null ? dto.getGyro().getSpeed() : null)
                .posture(toPosturePayload(dto.getPosture(), measuredAt))
                .frontDistance(frontDist)
                .gas(dto.getGas() != null ?
                        SensorBroadcastDto.GasPayload.builder()
                                .level(dto.getGas().getLevel())
                                .unit(dto.getGas().getUnit())
                                .build()
                        : null)
                .temperature(dto.getEnvironment() != null ? dto.getEnvironment().getTemperature() : null)
                .humidity(dto.getEnvironment() != null ? dto.getEnvironment().getHumidity() : null)
                .obstacleWarning(frontDist != null && frontDist < OBSTACLE_WARN_CM)
                .position(dto.getPosition() != null ?
                        SensorBroadcastDto.PositionPayload.builder()
                                .posX(dto.getPosition().getPosX())
                                .posY(dto.getPosition().getPosY())
                                .heading(dto.getPosition().getHeading())
                                .build()
                        : null)
                .build();
    }

    private SensorBroadcastDto.PosturePayload toPosturePayload(
            SensorDataDto.PosturePayload posture, long sensorMeasuredAt) {
        if (posture == null) return null;
        long postureMeasuredAt = posture.getSampleAgeMs() == null
                ? sensorMeasuredAt
                : sensorMeasuredAt - posture.getSampleAgeMs();
        return SensorBroadcastDto.PosturePayload.builder()
                .imuEnabled(posture.getImuEnabled())
                .busFault(posture.getBusFault())
                .roll(posture.getRoll())
                .pitch(posture.getPitch())
                .state(posture.getState())
                .sampleAgeMs(posture.getSampleAgeMs())
                .sequence(posture.getSequence())
                .sampleRateHz(posture.getSampleRateHz())
                .consecutiveFailures(posture.getConsecutiveFailures())
                .compensationEnabled(posture.getCompensationEnabled())
                .compensationState(posture.getCompensationState())
                .compensationScale(posture.getCompensationScale())
                .appliedRoll(posture.getAppliedRoll())
                .appliedPitch(posture.getAppliedPitch())
                .measuredAt(postureMeasuredAt)
                .build();
    }

    private Integer getFrontDistanceCm(SensorDataDto dto) {
        if (dto.getDistance() == null || dto.getDistance().getFront() == null) return null;

        int distance = dto.getDistance().getFront();
        String unit = dto.getDistance().getUnit();
        if (unit != null && unit.equalsIgnoreCase("mm")) {
            return Math.max(0, Math.round(distance / 10.0f));
        }
        return distance;
    }
}
