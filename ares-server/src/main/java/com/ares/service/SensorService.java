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

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

@Slf4j
@Service
@RequiredArgsConstructor
public class SensorService {

    private static final int OBSTACLE_WARN_CM = 20;

    private final SensorLogRepository sensorLogRepository;
    private final ZoneRepository zoneRepository;
    private final WebSocketPublisher webSocketPublisher;
    private final SensorRealtimeStore realtimeStore;

    @Transactional
    public void process(SensorDataDto dto) {
        validate(dto);
        Mission mission = resolveMission(dto);
        dto.setMissionId(mission == null ? null : mission.getId());

        SensorBroadcastDto broadcastDto = toBroadcastDto(dto);
        realtimeStore.update(broadcastDto);
        webSocketPublisher.broadcastSensor(broadcastDto);

        // 배정되지 않은 로봇의 유휴 센서는 실시간 상태만 갱신하고 DB 이력은 쌓지 않는다.
        if (mission != null) {
            SensorLog sensorLog = toEntity(dto, mission);
            sensorLogRepository.save(sensorLog);
        }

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
        }
        if (dto.getGas() != null) {
            requireRange(dto.getGas().getLevel(), 0.0, 1_000_000.0, "gas");
        }
        if (dto.getGyro() != null) {
            requireRange(dto.getGyro().getGyroX(), -2_000.0, 2_000.0, "gyroX");
            requireRange(dto.getGyro().getGyroY(), -2_000.0, 2_000.0, "gyroY");
            requireRange(dto.getGyro().getGyroZ(), -2_000.0, 2_000.0, "gyroZ");
            requireRange(dto.getGyro().getAccelX(), -200.0, 200.0, "accelX");
            requireRange(dto.getGyro().getAccelY(), -200.0, 200.0, "accelY");
            requireRange(dto.getGyro().getSpeed(), 0.0, 5.0, "speed");
        }
        if (dto.getPosition() != null) {
            requireRange(dto.getPosition().getPosX(), -10_000.0, 10_000.0, "posX");
            requireRange(dto.getPosition().getPosY(), -10_000.0, 10_000.0, "posY");
            requireRange(dto.getPosition().getHeading(), 0.0, 360.0, "heading");
        }
    }

    private void requireRange(Double value, double minimum, double maximum, String field) {
        if (value != null && (!Double.isFinite(value) || value < minimum || value > maximum)) {
            throw new IllegalArgumentException(field + " 값이 허용 범위를 벗어났습니다.");
        }
    }

    private Mission resolveMission(SensorDataDto dto) {
        if (dto.getRobotId() != null && !dto.getRobotId().isBlank()) {
            return zoneRepository
                    .findTopByRobotIdAndStatusOrderByIdDesc(dto.getRobotId(), Zone.ZoneStatus.RUNNING)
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
                .gyroX(dto.getGyro() != null ? dto.getGyro().getGyroX() : null)
                .gyroY(dto.getGyro() != null ? dto.getGyro().getGyroY() : null)
                .gyroZ(dto.getGyro() != null ? dto.getGyro().getGyroZ() : null)
                .accelX(dto.getGyro() != null ? dto.getGyro().getAccelX() : null)
                .accelY(dto.getGyro() != null ? dto.getGyro().getAccelY() : null)
                .speed(dto.getGyro() != null ? dto.getGyro().getSpeed() : null)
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
