package com.ares.service;

import com.ares.domain.dto.SensorBroadcastDto;
import com.ares.domain.dto.SensorDataDto;
import com.ares.domain.entity.Mission;
import com.ares.domain.entity.SensorLog;
import com.ares.domain.entity.Zone;
import com.ares.repository.SensorLogRepository;
import com.ares.repository.ZoneRepository;
import com.ares.websocket.WebSocketPublisher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SensorServiceTest {

    @Test
    void doesNotPersistIdleRobotSensorWithoutMission() {
        SensorLogRepository sensorLogs = mock(SensorLogRepository.class);
        SensorRealtimeStore realtimeStore = new SensorRealtimeStore();
        SensorService service = new SensorService(
                sensorLogs, mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), realtimeStore);
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-idle");
        dto.setTimestamp(System.currentTimeMillis());

        service.process(dto);

        verify(sensorLogs, never()).save(org.mockito.ArgumentMatchers.any());
        assertEquals("robot-idle", realtimeStore.getLatest("robot-idle").orElseThrow().getRobotId());
    }

    @Test
    void rejectsNonFiniteSensorValue() {
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), new SensorRealtimeStore());
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-01");
        dto.setTimestamp(System.currentTimeMillis());
        SensorDataDto.GyroPayload gyro = new SensorDataDto.GyroPayload();
        gyro.setGyroX(Double.NaN);
        dto.setGyro(gyro);

        assertThrows(IllegalArgumentException.class, () -> service.process(dto));
    }

    @Test
    void infersMissionFromRunningRobotAssignmentAndConvertsMillimeters() {
        SensorLogRepository sensorLogs = mock(SensorLogRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SensorRealtimeStore realtimeStore = new SensorRealtimeStore();
        SensorService service = new SensorService(
                sensorLogs, zones, webSocket, realtimeStore);

        Mission mission = Mission.builder().id(42L).build();
        Zone zone = Zone.builder()
                .id(7L)
                .mission(mission)
                .robotId("robot-01")
                .status(Zone.ZoneStatus.RUNNING)
                .build();
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc(
                "robot-01", Zone.ZoneStatus.RUNNING)).thenReturn(Optional.of(zone));

        SensorDataDto.DistancePayload distance = new SensorDataDto.DistancePayload();
        distance.setFront(174);
        distance.setUnit("mm");
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-01");
        dto.setTimestamp(System.currentTimeMillis());
        dto.setDistance(distance);

        service.process(dto);

        ArgumentCaptor<SensorLog> logCaptor = ArgumentCaptor.forClass(SensorLog.class);
        verify(sensorLogs).save(logCaptor.capture());
        assertEquals(42L, dto.getMissionId());
        assertEquals(42L, logCaptor.getValue().getMission().getId());
        assertEquals(17, logCaptor.getValue().getFrontDistance());

        SensorBroadcastDto latest = realtimeStore.getLatest("robot-01").orElseThrow();
        assertEquals(42L, latest.getMissionId());
        assertEquals(17, latest.getFrontDistance());
    }

    @Test
    void preservesDeviceMeasurementTimeAndRecordsIndependentReceiptTime() {
        SensorRealtimeStore realtimeStore = new SensorRealtimeStore();
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), realtimeStore);
        long measuredAt = System.currentTimeMillis() - 2_000L;
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-time");
        dto.setTimestamp(measuredAt);
        long beforeReceipt = System.currentTimeMillis();

        service.process(dto);

        long afterReceipt = System.currentTimeMillis();
        SensorBroadcastDto latest = realtimeStore.getLatest("robot-time").orElseThrow();
        assertEquals(measuredAt, latest.getMeasuredAt());
        assertTrue(latest.getReceivedAt() >= beforeReceipt);
        assertTrue(latest.getReceivedAt() <= afterReceipt);
        assertTrue(latest.getReceivedAt() > latest.getMeasuredAt());
    }

    @Test
    void realtimeExpiryUsesReceiptTimeInsteadOfOldMeasurementTime() {
        SensorRealtimeStore store = new SensorRealtimeStore();
        long now = System.currentTimeMillis();
        store.update(SensorBroadcastDto.builder()
                .robotId("recently-received")
                .measuredAt(now - 300_000L)
                .receivedAt(now)
                .build());
        store.update(SensorBroadcastDto.builder()
                .robotId("stale-receipt")
                .measuredAt(now)
                .receivedAt(now - 6_000L)
                .build());

        assertTrue(store.getLatest("recently-received").isPresent());
        assertFalse(store.getLatest("stale-receipt").isPresent());
    }

    @Test
    void rejectsSensorWithoutDeviceMeasurementTimestamp() {
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), new SensorRealtimeStore());
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-no-time");

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class, () -> service.process(dto));

        assertTrue(error.getMessage().contains("timestamp"));
    }
}
