package com.ares.service;

import com.ares.domain.dto.SensorBroadcastDto;
import com.ares.domain.entity.SurvivorMark;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.HexFormat;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Configurable environmental ordering heuristic, never a survival probability or medical triage. */
@Component
public class EnvironmentPriorityCalculator {
    public static final String MODEL = "ENVIRONMENT_HEURISTIC_V2";
    private static final long MAX_AGE_MS = 5_000;
    private final double tempBaseline;
    private final double tempUpper;
    private final double humidityBoost;
    private final double gasBaseline;
    private final double gasUpper;
    private final String gasUnit;
    private final String model;

    public EnvironmentPriorityCalculator(
            @Value("${ares.priority.temp-baseline:25}") double tempBaseline,
            @Value("${ares.priority.temp-upper:50}") double tempUpper,
            @Value("${ares.priority.humidity-boost:0.2}") double humidityBoost,
            @Value("${ares.priority.gas-baseline:0}") double gasBaseline,
            @Value("${ares.priority.gas-upper:1023}") double gasUpper,
            @Value("${ares.priority.gas-unit:adc}") String gasUnit) {
        if (!Double.isFinite(tempBaseline) || !Double.isFinite(tempUpper)
                || tempBaseline < -50 || tempUpper > 100 || tempUpper <= tempBaseline
                || !Double.isFinite(humidityBoost) || humidityBoost < 0 || humidityBoost > 1
                || !Double.isFinite(gasBaseline) || !Double.isFinite(gasUpper)
                || gasBaseline < 0 || gasUpper <= gasBaseline || gasUpper > 1_000_000
                || gasUnit == null || !gasUnit.matches("[a-zA-Z%][a-zA-Z0-9%/_-]{0,15}")
                || ("adc".equals(gasUnit) && gasUpper > 1023)) {
            throw new IllegalArgumentException("Invalid ares.priority environmental heuristic configuration");
        }
        this.tempBaseline = tempBaseline;
        this.tempUpper = tempUpper;
        this.humidityBoost = humidityBoost;
        this.gasBaseline = gasBaseline;
        this.gasUpper = gasUpper;
        this.gasUnit = gasUnit;
        this.model = modelFor(tempBaseline, tempUpper, humidityBoost, gasBaseline, gasUpper, gasUnit);
    }

    /** Mutates only a newly created detection; callers must never re-evaluate stored detections. */
    public void snapshot(SurvivorMark mark, SensorBroadcastDto sensor, long detectedAt, long now) {
        mark.setPriorityModel(model);
        mark.setPriorityStatus("UNASSESSED");
        mark.setPriorityScore(null);
        String problem = validate(mark, sensor, detectedAt, now);
        if (problem != null) {
            mark.setPriorityReason(problem);
            return;
        }
        mark.setEnvironmentTemperature(sensor.getTemperature());
        mark.setEnvironmentHumidity(sensor.getHumidity());
        mark.setEnvironmentGasLevel(sensor.getGas().getLevel());
        mark.setEnvironmentGasUnit(sensor.getGas().getUnit());
        mark.setEnvironmentMeasuredAt(sensor.getMeasuredAt());
        mark.setEnvironmentDhtMeasuredAt(sensor.getEnvironmentMeasuredAt());
        double heat = clamp((sensor.getTemperature() - tempBaseline) / (tempUpper - tempBaseline));
        heat = clamp(heat * (1 + humidityBoost * sensor.getHumidity() / 100));
        double gas = clamp((sensor.getGas().getLevel() - gasBaseline) / (gasUpper - gasBaseline));
        mark.setPriorityScore(Math.round(1000 * (1 - (1 - heat) * (1 - gas))) / 10.0);
        mark.setPriorityStatus("SCORED");
        mark.setPriorityReason(null);
    }

    private String validate(SurvivorMark mark, SensorBroadcastDto sensor, long detectedAt, long now) {
        if (sensor == null) return "NO_RECENT_SENSOR";
        if (!Objects.equals(mark.getRobotId(), sensor.getRobotId())) return "ROBOT_MISMATCH";
        Long missionId = mark.getMission() == null ? null : mark.getMission().getId();
        if (missionId == null || !Objects.equals(missionId, sensor.getMissionId())) return "MISSION_MISMATCH";
        if (sensor.getMeasuredAt() == null || sensor.getReceivedAt() == null) return "MISSING_SENSOR_TIME";
        if (sensor.getMeasuredAt() > detectedAt || sensor.getMeasuredAt() > now || sensor.getReceivedAt() > now) return "FUTURE_SENSOR";
        if (sensor.getMeasuredAt() < detectedAt - MAX_AGE_MS
                || sensor.getReceivedAt() < now - MAX_AGE_MS) return "STALE_SENSOR";
        // Jetson's relative position is copied from a sensor message. Use that
        // exact message's environment rather than another position's readings.
        if (mark.getPositionMeasuredAt() != null
                && !mark.getPositionMeasuredAt().equals(sensor.getMeasuredAt())) return "POSITION_TIME_MISMATCH";
        if (sensor.getTemperature() == null || sensor.getHumidity() == null
                || sensor.getGas() == null || sensor.getGas().getLevel() == null) return "MISSING_ENVIRONMENT";
        if (sensor.getEnvironmentMeasuredAt() == null) return "MISSING_ENVIRONMENT_TIME";
        if (sensor.getEnvironmentMeasuredAt() > sensor.getMeasuredAt()
                || sensor.getEnvironmentMeasuredAt() > detectedAt
                || sensor.getEnvironmentMeasuredAt() > now) return "FUTURE_ENVIRONMENT";
        if (sensor.getEnvironmentMeasuredAt() < detectedAt - MAX_AGE_MS) return "STALE_ENVIRONMENT";
        if (!inRange(sensor.getTemperature(), -50, 100)
                || !inRange(sensor.getHumidity(), 0, 100)
                || !inRange(sensor.getGas().getLevel(), 0,
                        "adc".equals(sensor.getGas().getUnit()) ? 1023 : 1_000_000)) return "INVALID_ENVIRONMENT";
        if (!gasUnit.equals(sensor.getGas().getUnit())) return "UNSUPPORTED_GAS_UNIT";
        return null;
    }

    private static String modelFor(double tempBaseline, double tempUpper, double humidityBoost,
                                   double gasBaseline, double gasUpper, String gasUnit) {
        String parameters = tempBaseline + "|" + tempUpper + "|" + humidityBoost
                + "|" + gasBaseline + "|" + gasUpper + "|" + gasUnit;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(parameters.getBytes(StandardCharsets.UTF_8));
            return MODEL + ":" + HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static boolean inRange(double value, double min, double max) {
        return Double.isFinite(value) && value >= min && value <= max;
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }
}
