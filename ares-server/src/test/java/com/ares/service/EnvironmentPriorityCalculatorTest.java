package com.ares.service;

import com.ares.domain.dto.SensorBroadcastDto;
import com.ares.domain.entity.Mission;
import com.ares.domain.entity.SurvivorMark;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EnvironmentPriorityCalculatorTest {
    private final EnvironmentPriorityCalculator calculator = new EnvironmentPriorityCalculator(25, 50, 0.2, 0, 1023, "adc");
    private static final long NOW = 1_000_000L;

    @Test
    void temperatureGasAndHotHumidityMonotonicallyIncreaseScore() {
        for (int i = 0; i < 100; i++) {
            assertTrue(score(25 + i * .25, 50, 100) <= score(25 + (i + 1) * .25, 50, 100));
            assertTrue(score(30, 50, i * 10) <= score(30, 50, (i + 1) * 10));
            assertTrue(score(35, i, 100) <= score(35, i + 1, 100));
        }
        assertEquals(0, score(20, 100, 0));
        assertEquals(100, score(100, 100, 1023));
        assertEquals(50, score(25, 0, 511.5));
        assertEquals(22, score(30, 50, 0));
        assertEquals(61, score(30, 50, 511.5));
    }

    @Test
    void missingInvalidOrDifferentGasUnitsAreUnassessedNeverZero() {
        assertReason(null, "NO_RECENT_SENSOR");
        SensorBroadcastDto sensor = sensor(30, 40, 0);
        sensor.setTemperature(null);
        assertReason(sensor, "MISSING_ENVIRONMENT");
        sensor = sensor(30, 40, 0); sensor.setHumidity(Double.NaN);
        assertReason(sensor, "INVALID_ENVIRONMENT");
        assertReason(sensor(30, 40, 1024), "INVALID_ENVIRONMENT");
        assertReason(sensor(30, 101, 20), "INVALID_ENVIRONMENT");
        assertReason(sensor(101, 40, 20), "INVALID_ENVIRONMENT");
        sensor = sensor(30, 40, 20); sensor.getGas().setUnit("ppm");
        assertReason(sensor, "UNSUPPORTED_GAS_UNIT");
        sensor.getGas().setUnit(null);
        assertReason(sensor, "UNSUPPORTED_GAS_UNIT");
    }

    @Test
    void requiresSameRobotMissionAndFreshNonFutureMeasurementAndReceipt() {
        SensorBroadcastDto sensor = sensor(30, 40, 0); sensor.setRobotId("other");
        assertReason(sensor, "ROBOT_MISMATCH");
        sensor = sensor(30, 40, 0); sensor.setMissionId(99L);
        assertReason(sensor, "MISSION_MISMATCH");
        sensor = sensor(30, 40, 0); sensor.setMeasuredAt(NOW - 5001);
        assertReason(sensor, "STALE_SENSOR");
        sensor = sensor(30, 40, 0); sensor.setReceivedAt(NOW - 5001);
        assertReason(sensor, "STALE_SENSOR");
        sensor = sensor(30, 40, 0); sensor.setMeasuredAt(NOW + 1);
        assertReason(sensor, "FUTURE_SENSOR");
        sensor = sensor(30, 40, 0); sensor.setReceivedAt(NOW + 1);
        assertReason(sensor, "FUTURE_SENSOR");
        sensor = sensor(30, 40, 0); sensor.setMeasuredAt(null);
        assertReason(sensor, "MISSING_SENSOR_TIME");
        sensor = sensor(30, 40, 0); sensor.setMeasuredAt(NOW - 5000); sensor.setEnvironmentMeasuredAt(NOW - 5000); sensor.setReceivedAt(NOW - 5000);
        SurvivorMark mark = mark(); calculator.snapshot(mark, sensor, NOW, NOW);
        assertEquals("SCORED", mark.getPriorityStatus());
        assertEquals(NOW - 5000, mark.getEnvironmentMeasuredAt());
        mark = mark(); mark.setMission(null); sensor.setMissionId(null);
        calculator.snapshot(mark, sensor, NOW, NOW);
        assertNull(mark.getPriorityScore());
        assertEquals("MISSION_MISMATCH", mark.getPriorityReason());
    }

    @Test
    void validatesConfigurationAndIdentifiesChangedScoringParameters() {
        assertThrows(IllegalArgumentException.class, () -> new EnvironmentPriorityCalculator(25,25,.2,0,1023,"adc"));
        assertThrows(IllegalArgumentException.class, () -> new EnvironmentPriorityCalculator(25,50,-.1,0,1023,"adc"));
        assertThrows(IllegalArgumentException.class, () -> new EnvironmentPriorityCalculator(25,50,.2,10,10,"adc"));
        assertThrows(IllegalArgumentException.class, () -> new EnvironmentPriorityCalculator(25,50,.2,0,1024,"adc"));
        assertThrows(IllegalArgumentException.class, () -> new EnvironmentPriorityCalculator(25,50,.2,0,1023,""));
        SurvivorMark original = mark(); calculator.snapshot(original, sensor(30,50,30), NOW,NOW);
        SurvivorMark changed = mark();
        new EnvironmentPriorityCalculator(20,50,.2,0,1023,"adc").snapshot(changed,sensor(30,50,30),NOW,NOW);
        assertTrue(original.getPriorityModel().startsWith("ENVIRONMENT_HEURISTIC_V2:"));
        assertNotEquals(original.getPriorityModel(), changed.getPriorityModel());
        assertNotEquals(original.getPriorityScore(), changed.getPriorityScore());
    }

    @Test
    void environmentMustMatchThePositionMeasurementWhenItsTimestampIsProvided() {
        SurvivorMark matching = mark(); matching.setPositionMeasuredAt(NOW);
        calculator.snapshot(matching, sensor(30, 50, 100), NOW, NOW);
        assertEquals("SCORED", matching.getPriorityStatus());
        for (long positionAt : new long[]{NOW - 1000, NOW + 200}) {
            SurvivorMark mismatched = mark(); mismatched.setPositionMeasuredAt(positionAt);
            calculator.snapshot(mismatched, sensor(30, 50, 100), NOW, NOW);
            assertEquals("UNASSESSED", mismatched.getPriorityStatus());
            assertEquals("POSITION_TIME_MISMATCH", mismatched.getPriorityReason());
            assertNull(mismatched.getPriorityScore());
            assertNull(mismatched.getEnvironmentMeasuredAt());
        }
    }

    @Test
    void independentlyChecksDhtTimeInsteadOfTreatingFreshFramesAsFreshTemperature() {
        SensorBroadcastDto sensor = sensor(40, 50, 100);
        sensor.setEnvironmentMeasuredAt(null);
        assertReason(sensor, "MISSING_ENVIRONMENT_TIME");
        sensor.setEnvironmentMeasuredAt(NOW - 5001);
        assertReason(sensor, "STALE_ENVIRONMENT");
        sensor.setEnvironmentMeasuredAt(NOW + 1);
        assertReason(sensor, "FUTURE_ENVIRONMENT");
        sensor.setMeasuredAt(NOW - 1000);
        sensor.setEnvironmentMeasuredAt(NOW - 500);
        assertReason(sensor, "FUTURE_ENVIRONMENT");
        sensor.setEnvironmentMeasuredAt(NOW - 5000);
        SurvivorMark mark = mark();
        mark.setPositionMeasuredAt(NOW - 1000);
        calculator.snapshot(mark, sensor, NOW, NOW);
        assertEquals("SCORED", mark.getPriorityStatus());
        assertEquals(NOW - 1000, mark.getEnvironmentMeasuredAt());
        assertEquals(NOW - 5000, mark.getEnvironmentDhtMeasuredAt());
    }

    private double score(double temperature, double humidity, double gas) {
        SurvivorMark mark = mark(); calculator.snapshot(mark, sensor(temperature, humidity, gas), NOW, NOW);
        assertEquals("SCORED", mark.getPriorityStatus());
        assertNull(mark.getPriorityReason());
        assertTrue(mark.getPriorityScore() >= 0 && mark.getPriorityScore() <= 100);
        return mark.getPriorityScore();
    }
    private void assertReason(SensorBroadcastDto sensor, String reason) {
        SurvivorMark mark = mark(); calculator.snapshot(mark, sensor, NOW, NOW);
        assertEquals("UNASSESSED", mark.getPriorityStatus());
        assertNull(mark.getPriorityScore());
        assertNull(mark.getEnvironmentMeasuredAt());
        assertEquals(reason, mark.getPriorityReason());
    }
    private SurvivorMark mark() {
        return SurvivorMark.builder().robotId("robot-01").mission(Mission.builder().id(42L).build()).build();
    }
    private SensorBroadcastDto sensor(double temperature, double humidity, double gas) {
        return SensorBroadcastDto.builder().robotId("robot-01").missionId(42L).temperature(temperature)
                .humidity(humidity).gas(SensorBroadcastDto.GasPayload.builder().level(gas).unit("adc").build())
                .measuredAt(NOW).environmentMeasuredAt(NOW).receivedAt(NOW).build();
    }
}
