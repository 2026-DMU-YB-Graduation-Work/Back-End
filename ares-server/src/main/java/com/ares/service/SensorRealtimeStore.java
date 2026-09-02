package com.ares.service;

import com.ares.domain.dto.SensorBroadcastDto;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.time.Duration;

@Component
public class SensorRealtimeStore {

    private static final Duration MAX_SENSOR_AGE = Duration.ofSeconds(5);

    private final Map<String, SensorBroadcastDto> latestByRobot = new ConcurrentHashMap<>();

    public boolean isNewerThanLatest(String robotId, Long measuredAt) {
        if (robotId == null || measuredAt == null) return false;
        SensorBroadcastDto current = latestByRobot.get(robotId);
        return current == null || current.getMeasuredAt() == null
                || current.getMeasuredAt() < measuredAt;
    }

    public boolean update(SensorBroadcastDto sensor) {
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
        return accepted[0];
    }

    public Optional<SensorBroadcastDto> getLatest(String robotId) {
        SensorBroadcastDto latest = latestByRobot.get(robotId);
        if (latest == null || latest.getReceivedAt() == null) return Optional.empty();
        long maximumAgeMillis = MAX_SENSOR_AGE.toMillis();
        if (latest.getReceivedAt() < System.currentTimeMillis() - maximumAgeMillis) {
            latestByRobot.remove(robotId, latest);
            return Optional.empty();
        }
        return Optional.of(latest);
    }
}
