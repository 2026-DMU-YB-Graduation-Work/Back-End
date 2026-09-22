package com.ares.service;

import com.ares.domain.dto.SensorBroadcastDto;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.time.Clock;
import java.time.Duration;

@Component
public class SensorRealtimeStore {

    private static final Duration MAX_SENSOR_AGE = Duration.ofSeconds(5);
    private static final int MAX_HISTORY_PER_ROBOT = 64;

    private final Map<String, SensorBroadcastDto> latestByRobot = new ConcurrentHashMap<>();
    private final Map<String, Deque<SensorBroadcastDto>> historyByRobot = new HashMap<>();
    private final Clock clock;

    public SensorRealtimeStore() {
        this(Clock.systemUTC());
    }

    SensorRealtimeStore(Clock clock) {
        this.clock = clock;
    }

    public synchronized boolean isNewerThanLatest(String robotId, Long measuredAt) {
        if (robotId == null || measuredAt == null) return false;
        SensorBroadcastDto current = latestByRobot.get(robotId);
        return current == null || current.getMeasuredAt() == null
                || current.getMeasuredAt() < measuredAt;
    }

    public synchronized boolean update(SensorBroadcastDto sensor) {
        if (sensor == null || sensor.getRobotId() == null || sensor.getMeasuredAt() == null) {
            return false;
        }
        final boolean[] accepted = {false};
        latestByRobot.compute(sensor.getRobotId(), (ignored, current) -> {
            if (current != null && current.getMeasuredAt() != null
                    && current.getMeasuredAt() >= sensor.getMeasuredAt()) {
                return current;
            }
            accepted[0] = true;
            return sensor;
        });
        if (accepted[0]) {
            Deque<SensorBroadcastDto> history = historyByRobot.computeIfAbsent(
                    sensor.getRobotId(), ignored -> new ArrayDeque<>());
            history.addLast(copyEnvironment(sensor));
            pruneHistory(history, clock.millis());
            while (history.size() > MAX_HISTORY_PER_ROBOT) history.removeFirst();
            if (history.isEmpty()) historyByRobot.remove(sensor.getRobotId());
        }
        return accepted[0];
    }

    public synchronized Optional<SensorBroadcastDto> getLatest(String robotId) {
        SensorBroadcastDto latest = latestByRobot.get(robotId);
        if (latest == null || latest.getReceivedAt() == null) return Optional.empty();
        long maximumAgeMillis = MAX_SENSOR_AGE.toMillis();
        if (latest.getReceivedAt() < clock.millis() - maximumAgeMillis) {
            latestByRobot.remove(robotId, latest);
            return Optional.empty();
        }
        return Optional.of(latest);
    }

    /**
     * Environmental snapshot for a delayed detection, not the latest telemetry API.
     * History copies only priority inputs, including nested gas values, so later changes
     * to a published mutable DTO cannot alter an older detection's evidence.
     */
    public synchronized Optional<SensorBroadcastDto> getForDetection(
            String robotId, Long missionId, long detectedAt) {
        return getForDetection(robotId, missionId, detectedAt, null);
    }

    public synchronized Optional<SensorBroadcastDto> getForDetection(
            String robotId, Long missionId, long detectedAt, Long positionMeasuredAt) {
        if (robotId == null || missionId == null) return Optional.empty();
        Deque<SensorBroadcastDto> history = historyByRobot.get(robotId);
        if (history == null) return Optional.empty();
        long now = clock.millis();
        pruneHistory(history, now);
        if (history.isEmpty()) {
            historyByRobot.remove(robotId);
            return Optional.empty();
        }
        return history.stream()
                .filter(sensor -> Objects.equals(missionId, sensor.getMissionId()))
                .filter(sensor -> positionMeasuredAt == null
                        || Objects.equals(positionMeasuredAt, sensor.getMeasuredAt()))
                .filter(sensor -> sensor.getMeasuredAt() <= detectedAt
                        && sensor.getMeasuredAt() <= now
                        && sensor.getMeasuredAt() >= detectedAt - MAX_SENSOR_AGE.toMillis()
                        && sensor.getReceivedAt() <= now)
                .max(java.util.Comparator.comparingLong(SensorBroadcastDto::getMeasuredAt))
                .map(SensorRealtimeStore::copyEnvironment);
    }

    private static void pruneHistory(Deque<SensorBroadcastDto> history, long now) {
        // Receipt time is server-owned. Never prune relative to the newest device time:
        // one clock-skewed future sample must not discard valid preceding samples.
        history.removeIf(sensor -> sensor.getReceivedAt() == null
                || sensor.getReceivedAt() < now - MAX_SENSOR_AGE.toMillis());
    }

    private static SensorBroadcastDto copyEnvironment(SensorBroadcastDto sensor) {
        return SensorBroadcastDto.builder()
                .robotId(sensor.getRobotId()).missionId(sensor.getMissionId())
                .measuredAt(sensor.getMeasuredAt()).receivedAt(sensor.getReceivedAt())
                .environmentMeasuredAt(sensor.getEnvironmentMeasuredAt())
                .temperature(sensor.getTemperature()).humidity(sensor.getHumidity())
                .gas(sensor.getGas() == null ? null : SensorBroadcastDto.GasPayload.builder()
                        .level(sensor.getGas().getLevel()).unit(sensor.getGas().getUnit()).build())
                .build();
    }
}
