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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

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
    void preservesDeadReckoningPositionAndMeasuredAtInStompBroadcastDto() {
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SensorRealtimeStore realtimeStore = new SensorRealtimeStore();
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                webSocket, realtimeStore);
        long measuredAt = System.currentTimeMillis() - 250L;
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-position");
        dto.setTimestamp(measuredAt);
        SensorDataDto.PositionPayload position = new SensorDataDto.PositionPayload();
        position.setPosX(1.234);
        position.setPosY(-0.567);
        position.setHeading(271.5);
        dto.setPosition(position);

        assertTrue(service.process(dto));

        ArgumentCaptor<SensorBroadcastDto> broadcastCaptor =
                ArgumentCaptor.forClass(SensorBroadcastDto.class);
        verify(webSocket).broadcastSensor(broadcastCaptor.capture());
        SensorBroadcastDto broadcast = broadcastCaptor.getValue();
        assertEquals(measuredAt, broadcast.getMeasuredAt());
        assertEquals(1.234, broadcast.getPosition().getPosX());
        assertEquals(-0.567, broadcast.getPosition().getPosY());
        assertEquals(271.5, broadcast.getPosition().getHeading());

        SensorBroadcastDto latest = realtimeStore.getLatest("robot-position").orElseThrow();
        assertEquals(measuredAt, latest.getMeasuredAt());
        assertEquals(1.234, latest.getPosition().getPosX());
        assertEquals(-0.567, latest.getPosition().getPosY());
        assertEquals(271.5, latest.getPosition().getHeading());
    }

    @Test
    void rejectsNonFiniteDeadReckoningPositionValues() {
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), new SensorRealtimeStore());
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-invalid-position");
        dto.setTimestamp(System.currentTimeMillis());
        SensorDataDto.PositionPayload position = new SensorDataDto.PositionPayload();
        position.setPosX(Double.NaN);
        position.setPosY(0.0);
        position.setHeading(0.0);
        dto.setPosition(position);

        assertThrows(IllegalArgumentException.class, () -> service.process(dto));

        position.setPosX(0.0);
        position.setPosY(Double.POSITIVE_INFINITY);
        assertThrows(IllegalArgumentException.class, () -> service.process(dto));

        position.setPosY(0.0);
        position.setHeading(Double.NEGATIVE_INFINITY);
        assertThrows(IllegalArgumentException.class, () -> service.process(dto));
    }

    @Test
    void preservesPartialPositionUnderLegacyOptionalFieldContract() {
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                webSocket, new SensorRealtimeStore());
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-partial-position");
        dto.setTimestamp(System.currentTimeMillis());
        SensorDataDto.PositionPayload position = new SensorDataDto.PositionPayload();
        position.setPosX(2.5);
        dto.setPosition(position);

        assertTrue(service.process(dto));

        ArgumentCaptor<SensorBroadcastDto> broadcastCaptor =
                ArgumentCaptor.forClass(SensorBroadcastDto.class);
        verify(webSocket).broadcastSensor(broadcastCaptor.capture());
        SensorBroadcastDto.PositionPayload broadcastPosition =
                broadcastCaptor.getValue().getPosition();
        assertEquals(2.5, broadcastPosition.getPosX());
        assertNull(broadcastPosition.getPosY());
        assertNull(broadcastPosition.getHeading());
    }

    @Test
    void validatesAndBroadcastsAccelZAndPostureWithoutPersistingNewColumns() {
        SensorRealtimeStore realtimeStore = new SensorRealtimeStore();
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), realtimeStore);
        long measuredAt = System.currentTimeMillis();
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-posture");
        dto.setTimestamp(measuredAt);
        SensorDataDto.GyroPayload gyro = new SensorDataDto.GyroPayload();
        gyro.setAccelZ(9.80665);
        dto.setGyro(gyro);
        SensorDataDto.PosturePayload posture = new SensorDataDto.PosturePayload();
        posture.setRoll(2.5);
        posture.setPitch(-1.25);
        posture.setState("ACTIVE");
        posture.setSampleAgeMs(8L);
        posture.setSequence(12L);
        posture.setSampleRateHz(100.0);
        posture.setConsecutiveFailures(0);
        posture.setCompensationEnabled(true);
        posture.setCompensationState("DEGRADED");
        posture.setCompensationScale(0.5);
        posture.setAppliedRoll(1.25);
        posture.setAppliedPitch(-0.75);
        dto.setPosture(posture);

        service.process(dto);

        SensorBroadcastDto latest = realtimeStore.getLatest("robot-posture").orElseThrow();
        assertEquals(9.80665, latest.getAccelZ());
        assertEquals("ACTIVE", latest.getPosture().getState());
        assertEquals(2.5, latest.getPosture().getRoll());
        assertEquals(measuredAt - 8L, latest.getPosture().getMeasuredAt());
        assertEquals(true, latest.getPosture().getCompensationEnabled());
        assertEquals("DEGRADED", latest.getPosture().getCompensationState());
        assertEquals(0.5, latest.getPosture().getCompensationScale());
        assertEquals(1.25, latest.getPosture().getAppliedRoll());
    }

    @Test
    void rejectsInvalidPostureStateAndOutOfRangeValues() {
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), new SensorRealtimeStore());
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-posture");
        dto.setTimestamp(System.currentTimeMillis());
        SensorDataDto.PosturePayload posture = new SensorDataDto.PosturePayload();
        posture.setState("UNKNOWN");
        dto.setPosture(posture);
        assertThrows(IllegalArgumentException.class, () -> service.process(dto));

        posture.setState("FAULT");
        posture.setRoll(Double.POSITIVE_INFINITY);
        assertThrows(IllegalArgumentException.class, () -> service.process(dto));

        posture.setRoll(0.0);
        posture.setSampleAgeMs(-1L);
        assertThrows(IllegalArgumentException.class, () -> service.process(dto));

        posture.setSampleAgeMs(0L);
        posture.setCompensationState("UNKNOWN");
        posture.setCompensationEnabled(true);
        posture.setCompensationScale(1.0);
        posture.setAppliedRoll(0.0);
        posture.setAppliedPitch(0.0);
        assertThrows(IllegalArgumentException.class, () -> service.process(dto));

        posture.setCompensationState("ACTIVE");
        posture.setCompensationScale(1.01);
        assertThrows(IllegalArgumentException.class, () -> service.process(dto));

        posture.setCompensationScale(1.0);
        posture.setAppliedPitch(-3.01);
        assertThrows(IllegalArgumentException.class, () -> service.process(dto));
    }

    @Test
    void validatesCompensationFieldsAsOneConsistentSnapshot() {
        SensorRealtimeStore realtimeStore = new SensorRealtimeStore();
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), realtimeStore);
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-compensation");
        dto.setTimestamp(System.currentTimeMillis());
        SensorDataDto.PosturePayload posture = new SensorDataDto.PosturePayload();
        posture.setState("ACTIVE");
        posture.setCompensationEnabled(false);
        posture.setCompensationState("ACTIVE");
        posture.setCompensationScale(0.0);
        posture.setAppliedRoll(0.0);
        posture.setAppliedPitch(0.0);
        dto.setPosture(posture);

        assertThrows(IllegalArgumentException.class, () -> service.process(dto));

        posture.setCompensationState("DISABLED");
        posture.setAppliedRoll(0.1);
        assertThrows(IllegalArgumentException.class, () -> service.process(dto));

        posture.setCompensationEnabled(true);
        posture.setCompensationState("INVALID");
        posture.setCompensationScale(0.5);
        posture.setAppliedRoll(1.0);
        posture.setAppliedPitch(-1.0);
        service.process(dto);
        SensorBroadcastDto latest = realtimeStore.getLatest("robot-compensation")
                .orElseThrow();
        // INVALID retains the last ACK-proven non-zero correction because the
        // PCA9685 physically holds the last accepted PWM frame.
        assertEquals("INVALID", latest.getPosture().getCompensationState());
        assertEquals(0.5, latest.getPosture().getCompensationScale());
        assertEquals(1.0, latest.getPosture().getAppliedRoll());
    }

    @Test
    void rejectsPartialCompensationSnapshotButAcceptsLegacyPostureWithoutIt() {
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), new SensorRealtimeStore());
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-partial");
        dto.setTimestamp(System.currentTimeMillis());
        SensorDataDto.PosturePayload posture = new SensorDataDto.PosturePayload();
        posture.setState("ACTIVE");
        dto.setPosture(posture);
        service.process(dto);

        posture.setCompensationEnabled(true);
        assertThrows(IllegalArgumentException.class, () -> service.process(dto));
    }

    @Test
    void remainsCompatibleWithSensorPayloadWithoutPosture() {
        SensorRealtimeStore realtimeStore = new SensorRealtimeStore();
        SensorService service = new SensorService(
                mock(SensorLogRepository.class), mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), realtimeStore);
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("legacy-robot");
        dto.setTimestamp(System.currentTimeMillis());

        service.process(dto);

        SensorBroadcastDto latest = realtimeStore.getLatest("legacy-robot").orElseThrow();
        assertEquals(null, latest.getPosture());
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
        verify(sensorLogs).saveAndFlush(logCaptor.capture());
        assertEquals(42L, dto.getMissionId());
        assertEquals(42L, logCaptor.getValue().getMission().getId());
        assertEquals("robot-01", logCaptor.getValue().getRobotId());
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

    @Test
    void discardsOutOfOrderAndDuplicateMeasurementsBeforeBroadcastAndPersistence() {
        SensorLogRepository sensorLogs = mock(SensorLogRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SensorRealtimeStore store = new SensorRealtimeStore();
        SensorService service = new SensorService(sensorLogs, zones, webSocket, store);
        Mission mission = Mission.builder().id(7L).build();
        Zone zone = Zone.builder().mission(mission).robotId("robot-order")
                .status(Zone.ZoneStatus.RUNNING).build();
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc(
                "robot-order", Zone.ZoneStatus.RUNNING)).thenReturn(Optional.of(zone));
        long latest = System.currentTimeMillis();

        SensorDataDto first = new SensorDataDto();
        first.setRobotId("robot-order");
        first.setTimestamp(latest);
        service.process(first);

        SensorDataDto duplicate = new SensorDataDto();
        duplicate.setRobotId("robot-order");
        duplicate.setTimestamp(latest);
        service.process(duplicate);

        SensorDataDto older = new SensorDataDto();
        older.setRobotId("robot-order");
        older.setTimestamp(latest - 1);
        service.process(older);

        verify(sensorLogs, times(1)).saveAndFlush(any(SensorLog.class));
        verify(webSocket, times(1)).broadcastSensor(any(SensorBroadcastDto.class));
        assertEquals(latest, store.getLatest("robot-order").orElseThrow().getMeasuredAt());
    }

    @Test
    void failedDatabaseWriteDoesNotConsumeRealtimeWatermarkAndRetrySucceeds() {
        SensorLogRepository sensorLogs = mock(SensorLogRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SensorRealtimeStore store = new SensorRealtimeStore();
        SensorService service = new SensorService(sensorLogs, zones, webSocket, store);
        Mission mission = Mission.builder().id(9L).build();
        Zone zone = Zone.builder().mission(mission).robotId("robot-retry")
                .status(Zone.ZoneStatus.RUNNING).build();
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc(
                "robot-retry", Zone.ZoneStatus.RUNNING)).thenReturn(Optional.of(zone));
        doThrow(new RuntimeException("database unavailable"))
                .doReturn(null)
                .when(sensorLogs).saveAndFlush(any(SensorLog.class));
        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId("robot-retry");
        dto.setTimestamp(System.currentTimeMillis());

        assertThrows(RuntimeException.class, () -> service.process(dto));
        assertTrue(store.getLatest("robot-retry").isEmpty());
        verify(webSocket, never()).broadcastSensor(any(SensorBroadcastDto.class));

        assertTrue(service.process(dto));
        assertTrue(store.getLatest("robot-retry").isPresent());
        verify(webSocket, times(1)).broadcastSensor(any(SensorBroadcastDto.class));
        verify(sensorLogs, times(2)).saveAndFlush(any(SensorLog.class));
    }
}
