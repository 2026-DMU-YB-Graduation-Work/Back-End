package com.ares.service;

import com.ares.domain.dto.SensorBroadcastDto;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SensorRealtimeStoreTest {
    private static final long NOW = 20_000;

    @Test
    void findsPrecedingSnapshotAfterNewTelemetryArrivesWithoutChangingLatestApi() {
        SensorRealtimeStore store = store();
        SensorBroadcastDto preceding = sensor("r1", 42L, NOW - 1500, NOW);
        SensorBroadcastDto following = sensor("r1", 42L, NOW, NOW);
        assertTrue(store.update(preceding));
        assertTrue(store.update(following));

        assertSame(following, store.getLatest("r1").orElseThrow());
        assertEquals(preceding.getMeasuredAt(), store.getForDetection("r1", 42L, NOW - 500)
                .orElseThrow().getMeasuredAt());
        assertFalse(store.isNewerThanLatest("r1", NOW));
    }

    @Test
    void selectsNewestMatchingMissionAndRobotOnly() {
        SensorRealtimeStore store = store();
        store.update(sensor("r1", 42L, NOW - 2000, NOW));
        store.update(sensor("r1", 42L, NOW - 1500, NOW));
        store.update(sensor("r1", 43L, NOW - 1000, NOW));
        store.update(sensor("r2", 42L, NOW - 500, NOW));

        assertEquals(NOW - 1500, store.getForDetection("r1", 42L, NOW).orElseThrow().getMeasuredAt());
        assertTrue(store.getForDetection("r1", 44L, NOW).isEmpty());
        assertTrue(store.getForDetection("r3", 42L, NOW).isEmpty());
        assertTrue(store.getForDetection("r1", null, NOW).isEmpty());
    }

    @Test
    void positionReferenceSelectsExactSnapshotInsteadOfNewerPreDetectionSample() {
        SensorRealtimeStore store = store();
        store.update(sensor("r1", 42L, NOW - 2000, NOW));
        store.update(sensor("r1", 42L, NOW - 1000, NOW));

        assertEquals(NOW - 2000, store.getForDetection("r1", 42L, NOW, NOW - 2000)
                .orElseThrow().getMeasuredAt());
        assertTrue(store.getForDetection("r1", 42L, NOW, NOW - 1500).isEmpty());
    }

    @Test
    void allowsFiveSecondBoundaryAndRejectsExpiredReceiptAndMeasurement() {
        Clock clock = mock(Clock.class);
        when(clock.millis()).thenReturn(NOW);
        SensorRealtimeStore store = new SensorRealtimeStore(clock);
        store.update(sensor("r1", 42L, NOW - 5000, NOW - 5000));
        assertTrue(store.getForDetection("r1", 42L, NOW).isPresent());
        assertTrue(store.getForDetection("r1", 42L, NOW + 1).isEmpty());

        when(clock.millis()).thenReturn(NOW + 1);
        assertTrue(store.getForDetection("r1", 42L, NOW).isEmpty());
        assertTrue(store.getLatest("r1").isEmpty());
    }

    @Test
    void futureDeviceClockDoesNotPrunePrecedingValidSample() {
        SensorRealtimeStore store = store();
        store.update(sensor("r1", 42L, NOW - 1000, NOW));
        store.update(sensor("r1", 42L, NOW + 60_000, NOW));

        assertEquals(NOW - 1000, store.getForDetection("r1", 42L, NOW).orElseThrow().getMeasuredAt());
        assertEquals(NOW + 60_000, store.getLatest("r1").orElseThrow().getMeasuredAt());
        assertTrue(store.getForDetection("r1", 42L, NOW - 1001).isEmpty());
    }

    @Test
    void rejectsMissingOrFutureReceiptAndFutureOnlyMeasurements() {
        SensorRealtimeStore store = store();
        store.update(sensor("missing", 42L, NOW, null));
        store.update(sensor("future-receipt", 42L, NOW, NOW + 1));
        store.update(sensor("future-measurement", 42L, NOW + 1, NOW));
        assertTrue(store.getForDetection("missing", 42L, NOW).isEmpty());
        assertTrue(store.getForDetection("future-receipt", 42L, NOW).isEmpty());
        assertTrue(store.getForDetection("future-measurement", 42L, NOW + 1).isEmpty());
    }

    @Test
    void boundsHistoryAndRejectsDuplicatesWithoutConsumingCapacity() {
        SensorRealtimeStore store = store();
        for (long measuredAt = NOW - 64; measuredAt < NOW; measuredAt++) {
            assertTrue(store.update(sensor("r1", 42L, measuredAt, NOW)));
        }
        for (int retry = 0; retry < 100; retry++) {
            assertFalse(store.update(sensor("r1", 42L, NOW - 1, NOW)));
        }
        assertTrue(store.getForDetection("r1", 42L, NOW - 64).isPresent());
        assertTrue(store.update(sensor("r1", 42L, NOW, NOW)));
        assertTrue(store.getForDetection("r1", 42L, NOW - 64).isEmpty());
        assertTrue(store.getForDetection("r1", 42L, NOW - 63).isPresent());
    }

    @Test
    void historyIsIndependentOfMutablePublishedAndReturnedDtos() {
        SensorRealtimeStore store = store();
        SensorBroadcastDto input = sensor("r1", 42L, NOW, NOW);
        store.update(input);
        input.setTemperature(99.0);
        input.setEnvironmentMeasuredAt(NOW);
        input.getGas().setLevel(1023.0);
        SensorBroadcastDto first = store.getForDetection("r1", 42L, NOW).orElseThrow();
        assertEquals(30.0, first.getTemperature());
        assertEquals(NOW - 1500, first.getEnvironmentMeasuredAt());
        assertEquals(511.5, first.getGas().getLevel());
        first.getGas().setLevel(0.0);
        assertEquals(511.5, store.getForDetection("r1", 42L, NOW).orElseThrow().getGas().getLevel());
    }

    private SensorRealtimeStore store() {
        return new SensorRealtimeStore(Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC));
    }

    private SensorBroadcastDto sensor(String robotId, Long missionId, long measuredAt, Long receivedAt) {
        return SensorBroadcastDto.builder().robotId(robotId).missionId(missionId)
                .measuredAt(measuredAt).environmentMeasuredAt(measuredAt - 1500).receivedAt(receivedAt).temperature(30.0).humidity(50.0)
                .gas(SensorBroadcastDto.GasPayload.builder().level(511.5).unit("adc").build()).build();
    }
}
