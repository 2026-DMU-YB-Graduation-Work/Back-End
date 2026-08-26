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

    public void update(SensorBroadcastDto sensor) {
        if (sensor.getRobotId() != null) {
            latestByRobot.put(sensor.getRobotId(), sensor);
        }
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
