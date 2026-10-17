package com.ares.service;

import com.ares.domain.dto.AlertDto;
import com.ares.domain.dto.SensorBroadcastDto;
import com.ares.domain.entity.Mission;
import com.ares.domain.entity.SurvivorMark;
import com.ares.domain.entity.Zone;
import com.ares.repository.SurvivorMarkRepository;
import com.ares.repository.ZoneRepository;
import com.ares.websocket.WebSocketPublisher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;

class SurvivorServiceTest {

    @Test
    void assignsPersonAlertToRunningRobotMission() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = service(marks, zones, webSocket);

        Mission mission = Mission.builder().id(42L).status(Mission.MissionStatus.IN_PROGRESS).build();
        Zone zone = Zone.builder()
                .id(7L)
                .mission(mission)
                .robotId("robot-01")
                .status(Zone.ZoneStatus.RUNNING)
                .assignedAt(com.ares.time.StorageTime.now().minusMinutes(1))
                .build();
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc(
                "robot-01", Zone.ZoneStatus.RUNNING)).thenReturn(Optional.of(zone));

        AlertDto alert = new AlertDto();
        alert.setRobotId("robot-01");
        long detectedAt = System.currentTimeMillis();
        alert.setTimestamp(detectedAt);
        alert.setDetectedAt(java.time.Instant.ofEpochMilli(detectedAt).toString());
        alert.setDetectionConfidence(0.91);

        service.mark(alert);

        ArgumentCaptor<SurvivorMark> captor = ArgumentCaptor.forClass(SurvivorMark.class);
        verify(marks).saveAndFlush(captor.capture());
        verify(webSocket).broadcastAlert(alert);
        assertEquals(42L, alert.getMissionId());
        assertEquals(42L, captor.getValue().getMission().getId());
        assertEquals(0.91, captor.getValue().getDetectionConfidence());
    }

    @Test
    void rejectsStalePersonAlert() {
        SurvivorService service = new SurvivorService(
                mock(SurvivorMarkRepository.class), mock(ZoneRepository.class),
                mock(WebSocketPublisher.class), mock(SurvivorMarkWriter.class), new SensorRealtimeStore(), defaultPriorityCalculator());
        AlertDto alert = new AlertDto();
        alert.setRobotId("robot-01");
        alert.setTimestamp(System.currentTimeMillis() - 301_000L);
        alert.setDetectionConfidence(0.9);

        assertThrows(IllegalArgumentException.class, () -> service.mark(alert));
    }

    @Test
    void requiresTimestampAndPreservesExtendedJetsonAlertContractForRealtimeClients() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = service(marks, zones, webSocket);
        AlertDto missingTimestamp = new AlertDto();
        missingTimestamp.setRobotId("robot-01");
        missingTimestamp.setDetectionConfidence(0.9);
        assertThrows(IllegalArgumentException.class, () -> service.mark(missingTimestamp));
        verify(webSocket, never()).broadcastAlert(missingTimestamp);

        Mission mission = Mission.builder().id(42L).status(Mission.MissionStatus.IN_PROGRESS).build();
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc(
                "robot-01", Zone.ZoneStatus.RUNNING)).thenReturn(Optional.of(
                Zone.builder().mission(mission).robotId("robot-01")
                        .status(Zone.ZoneStatus.RUNNING)
                .assignedAt(com.ares.time.StorageTime.now().minusMinutes(1)).build()));
        AlertDto alert = new AlertDto();
        alert.setRobotId("robot-01");
        long extendedDetectedAt = System.currentTimeMillis();
        alert.setTimestamp(extendedDetectedAt);
        alert.setDetectedAt(java.time.Instant.ofEpochMilli(extendedDetectedAt).toString());
        alert.setDetectionConfidence(0.91);
        alert.setEventId("evt-123");
        alert.setObjectType("person");
        alert.setEstimated(true);
        alert.setPositionEstimated(true);
        alert.setLocationSource("LATEST_SENSOR");
        alert.setPositionSource("COMMAND_DEAD_RECKONING");
        alert.setPositionMeasuredAt(extendedDetectedAt - 10L);
        alert.setFrameWidth(640);
        alert.setFrameHeight(480);
        AlertDto.BoundingBox box = new AlertDto.BoundingBox();
        box.setX(10.0);
        box.setY(20.0);
        box.setWidth(30.0);
        box.setHeight(40.0);
        alert.setBoundingBox(box);

        service.mark(alert);

        ArgumentCaptor<AlertDto> broadcast = ArgumentCaptor.forClass(AlertDto.class);
        verify(webSocket).broadcastAlert(broadcast.capture());
        assertEquals("evt-123", broadcast.getValue().getEventId());
        assertEquals("person", broadcast.getValue().getObjectType());
        assertEquals(640, broadcast.getValue().getFrameWidth());
        assertEquals(true, broadcast.getValue().getPositionEstimated());
        assertEquals(30.0, broadcast.getValue().getBoundingBox().getWidth());
        ArgumentCaptor<SurvivorMark> stored = ArgumentCaptor.forClass(SurvivorMark.class);
        verify(marks).saveAndFlush(stored.capture());
        assertEquals("evt-123", stored.getValue().getEventId());
        assertEquals("LATEST_SENSOR", stored.getValue().getLocationSource());
        assertEquals(30.0, stored.getValue().getBboxWidth());

        AlertDto partial = new AlertDto();
        partial.setRobotId("robot-01");
        partial.setTimestamp(System.currentTimeMillis());
        partial.setDetectionConfidence(0.8);
        AlertDto.BoundingBox partialBox = new AlertDto.BoundingBox();
        partialBox.setX(1.0);
        partial.setBoundingBox(partialBox);
        assertThrows(IllegalArgumentException.class, () -> service.mark(partial));
    }

    @Test
    void storesAndBroadcastsAlertWithoutRunningMission() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = service(marks, zones, webSocket);
        AlertDto alert = alert("evt-orphan");

        service.mark(alert);

        ArgumentCaptor<SurvivorMark> stored = ArgumentCaptor.forClass(SurvivorMark.class);
        verify(marks).saveAndFlush(stored.capture());
        assertEquals(null, stored.getValue().getMission());
        assertEquals(null, alert.getMissionId());
        verify(webSocket).broadcastAlert(alert);
    }

    @Test
    void duplicateEventIdIsIdempotent() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = service(marks, zones, webSocket);
        AlertDto alert = alert("evt-duplicate");
        when(marks.findByEventId("evt-duplicate"))
                .thenReturn(Optional.empty(), Optional.of(stored(alert)));

        service.mark(alert);
        service.mark(alert);

        verify(marks, times(1)).saveAndFlush(org.mockito.ArgumentMatchers.any());
        verify(webSocket, times(2)).broadcastAlert(alert);
    }

    @Test
    void concurrentUniqueLoserAcceptsOnlyExactCommittedRetry() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = service(marks, zones, webSocket);
        AlertDto alert = alert("evt-race");
        DataIntegrityViolationException duplicate =
                new DataIntegrityViolationException("uk_survivor_event_id");
        when(marks.findByEventId("evt-race"))
                .thenReturn(Optional.empty(), Optional.of(stored(alert)));
        when(marks.saveAndFlush(org.mockito.ArgumentMatchers.any())).thenThrow(duplicate);

        service.mark(alert);

        verify(webSocket).broadcastAlert(alert);
    }

    @Test
    void broadcastFailureIsRetriedFromCommittedExactEventWithoutAnotherInsert() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = service(marks, zones, webSocket);
        AlertDto alert = alert("evt-broadcast-retry");
        when(marks.findByEventId("evt-broadcast-retry"))
                .thenReturn(Optional.empty(), Optional.of(stored(alert)));
        org.mockito.Mockito.doThrow(new IllegalStateException("STOMP unavailable"))
                .doNothing().when(webSocket).broadcastAlert(alert);

        assertThrows(IllegalStateException.class, () -> service.mark(alert));
        service.mark(alert);

        verify(marks, times(1)).saveAndFlush(org.mockito.ArgumentMatchers.any());
        verify(webSocket, times(2)).broadcastAlert(alert);
    }

    @Test
    void reusedEventIdWithDifferentImmutablePayloadIsPoisonCollision() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = service(marks, zones, webSocket);
        AlertDto collision = alert("evt-collision");
        SurvivorMark stored = stored(collision);
        stored.setDetectionConfidence(0.1);
        when(marks.findByEventId("evt-collision")).thenReturn(Optional.of(stored));

        assertThrows(IllegalArgumentException.class, () -> service.mark(collision));

        verify(marks, never()).saveAndFlush(org.mockito.ArgumentMatchers.any());
        verify(webSocket, never()).broadcastAlert(collision);
    }

    @Test
    void unrelatedIntegrityFailureIsRetriedInsteadOfConsumedAsDuplicate() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = service(marks, zones, webSocket);
        AlertDto alert = alert("evt-db-failure");
        DataIntegrityViolationException failure =
                new DataIntegrityViolationException("foreign key unavailable");
        when(marks.findByEventId("evt-db-failure")).thenReturn(Optional.empty());
        when(marks.saveAndFlush(org.mockito.ArgumentMatchers.any())).thenThrow(failure);

        DataIntegrityViolationException thrown = assertThrows(
                DataIntegrityViolationException.class, () -> service.mark(alert));

        assertSame(failure, thrown);
        verify(webSocket, never()).broadcastAlert(alert);
    }

    private SurvivorService service(SurvivorMarkRepository marks, ZoneRepository zones,
                                    WebSocketPublisher webSocket) {
        return new SurvivorService(marks, zones, webSocket, new SurvivorMarkWriter(marks), new SensorRealtimeStore(), defaultPriorityCalculator());
    }

    @Test
    void savesDetectionEnvironmentAndKeepsItOnRetryAfterSensorsChange() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SensorRealtimeStore sensors = new SensorRealtimeStore();
        SurvivorService service = new SurvivorService(marks, zones, webSocket,
                new SurvivorMarkWriter(marks), sensors, defaultPriorityCalculator());
        Mission mission = Mission.builder().id(42L).status(Mission.MissionStatus.IN_PROGRESS).build();
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc("robot-01", Zone.ZoneStatus.RUNNING))
                .thenReturn(Optional.of(Zone.builder().mission(mission).robotId("robot-01")
                        .status(Zone.ZoneStatus.RUNNING)
                .assignedAt(com.ares.time.StorageTime.now().minusMinutes(1)).build()));
        AlertDto alert = alert("evt-snapshot");
        long measuredAt = alert.getTimestamp() - 1000;
        sensors.update(SensorBroadcastDto.builder().robotId("robot-01").missionId(42L)
                .temperature(30.0).humidity(50.0)
                .gas(SensorBroadcastDto.GasPayload.builder().level(511.5).unit("adc").build())
                .measuredAt(measuredAt).environmentMeasuredAt(measuredAt - 2000).receivedAt(System.currentTimeMillis()).build());
        service.mark(alert);

        ArgumentCaptor<SurvivorMark> captor = ArgumentCaptor.forClass(SurvivorMark.class);
        verify(marks).saveAndFlush(captor.capture());
        SurvivorMark saved = captor.getValue();
        assertEquals(61.0, saved.getPriorityScore());
        assertEquals("SCORED", saved.getPriorityStatus());
        assertEquals(30.0, saved.getEnvironmentTemperature());
        assertEquals(50.0, saved.getEnvironmentHumidity());
        assertEquals(511.5, saved.getEnvironmentGasLevel());
        assertEquals("adc", saved.getEnvironmentGasUnit());
        assertEquals(measuredAt, saved.getEnvironmentMeasuredAt());
        assertEquals(measuredAt - 2000, saved.getEnvironmentDhtMeasuredAt());

        when(marks.findByEventId(alert.getEventId())).thenReturn(Optional.of(saved));
        sensors.update(SensorBroadcastDto.builder().robotId("robot-01").missionId(42L)
                .temperature(50.0).humidity(100.0)
                .gas(SensorBroadcastDto.GasPayload.builder().level(1023.0).unit("adc").build())
                .measuredAt(alert.getTimestamp()).receivedAt(System.currentTimeMillis()).build());
        service.mark(alert);
        verify(marks, times(1)).saveAndFlush(org.mockito.ArgumentMatchers.any());
        assertEquals(61.0, saved.getPriorityScore());
        assertEquals(measuredAt, saved.getEnvironmentMeasuredAt());
        assertEquals(measuredAt - 2000, saved.getEnvironmentDhtMeasuredAt());
    }

    @Test
    void delayedAlertUsesItsPositionSnapshotDespiteNewerTelemetry() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        SensorRealtimeStore sensors = new SensorRealtimeStore();
        SurvivorService service = new SurvivorService(marks, zones, mock(WebSocketPublisher.class),
                new SurvivorMarkWriter(marks), sensors, defaultPriorityCalculator());
        Mission mission = Mission.builder().id(42L).status(Mission.MissionStatus.IN_PROGRESS).build();
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc("robot-01", Zone.ZoneStatus.RUNNING))
                .thenReturn(Optional.of(Zone.builder().mission(mission).robotId("robot-01")
                        .status(Zone.ZoneStatus.RUNNING)
                .assignedAt(com.ares.time.StorageTime.now().minusMinutes(1)).build()));
        AlertDto alert = alert("evt-delayed");
        alert.setTimestamp(alert.getTimestamp() - 500);
        long originalMeasuredAt = alert.getTimestamp() - 1500;
        alert.setPositionMeasuredAt(originalMeasuredAt);
        sensors.update(SensorBroadcastDto.builder().robotId("robot-01").missionId(42L)
                .temperature(30.0).humidity(50.0)
                .gas(SensorBroadcastDto.GasPayload.builder().level(511.5).unit("adc").build())
                .measuredAt(originalMeasuredAt).environmentMeasuredAt(originalMeasuredAt - 1000).receivedAt(System.currentTimeMillis()).build());
        // A newer sample preceding detection also must not replace its exact location evidence.
        sensors.update(SensorBroadcastDto.builder().robotId("robot-01").missionId(42L)
                .temperature(50.0).humidity(100.0)
                .gas(SensorBroadcastDto.GasPayload.builder().level(1023.0).unit("adc").build())
                .measuredAt(alert.getTimestamp() - 100).receivedAt(System.currentTimeMillis()).build());
        sensors.update(SensorBroadcastDto.builder().robotId("robot-01").missionId(42L)
                .temperature(50.0).humidity(100.0)
                .gas(SensorBroadcastDto.GasPayload.builder().level(1023.0).unit("adc").build())
                .measuredAt(alert.getTimestamp() + 200).receivedAt(System.currentTimeMillis()).build());

        service.mark(alert);

        ArgumentCaptor<SurvivorMark> stored = ArgumentCaptor.forClass(SurvivorMark.class);
        verify(marks).saveAndFlush(stored.capture());
        assertEquals("SCORED", stored.getValue().getPriorityStatus());
        assertEquals(61.0, stored.getValue().getPriorityScore());
        assertEquals(originalMeasuredAt, stored.getValue().getEnvironmentMeasuredAt());
        assertEquals(originalMeasuredAt - 1000, stored.getValue().getEnvironmentDhtMeasuredAt());
    }

    @Test
    void unavailablePositionSnapshotStaysUnassessedInsteadOfUsingAnotherSample() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        SensorRealtimeStore sensors = new SensorRealtimeStore();
        SurvivorService service = new SurvivorService(marks, zones, mock(WebSocketPublisher.class),
                new SurvivorMarkWriter(marks), sensors, defaultPriorityCalculator());
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc("robot-01", Zone.ZoneStatus.RUNNING))
                .thenReturn(Optional.of(Zone.builder().mission(Mission.builder().id(42L).status(Mission.MissionStatus.IN_PROGRESS).build())
                        .robotId("robot-01").status(Zone.ZoneStatus.RUNNING)
                .assignedAt(com.ares.time.StorageTime.now().minusMinutes(1)).build()));
        AlertDto alert = alert("evt-no-snapshot");
        alert.setPositionMeasuredAt(alert.getTimestamp() - 2000);
        sensors.update(SensorBroadcastDto.builder().robotId("robot-01").missionId(42L)
                .temperature(30.0).humidity(50.0)
                .gas(SensorBroadcastDto.GasPayload.builder().level(511.5).unit("adc").build())
                .measuredAt(alert.getTimestamp() - 1000).receivedAt(System.currentTimeMillis()).build());

        service.mark(alert);

        ArgumentCaptor<SurvivorMark> stored = ArgumentCaptor.forClass(SurvivorMark.class);
        verify(marks).saveAndFlush(stored.capture());
        assertEquals("UNASSESSED", stored.getValue().getPriorityStatus());
        assertEquals("NO_RECENT_SENSOR", stored.getValue().getPriorityReason());
        assertEquals(null, stored.getValue().getPriorityScore());
    }

    private SurvivorMark stored(AlertDto alert) {
        return SurvivorMark.builder()
                .eventId(alert.getEventId())
                .robotId(alert.getRobotId())
                .detectedAt(java.time.LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(alert.getTimestamp()),
                        java.time.ZoneId.of("Asia/Seoul")))
                .objectType(alert.getObjectType())
                .detectionConfidence(alert.getDetectionConfidence())
                .posX(alert.getPosX())
                .posY(alert.getPosY())
                .heading(alert.getHeading())
                .estimated(alert.getEstimated() != null
                        ? alert.getEstimated() : alert.getPositionEstimated())
                .locationSource(alert.getLocationSource())
                .positionSource(alert.getPositionSource())
                .positionMeasuredAt(alert.getPositionMeasuredAt())
                .frameWidth(alert.getFrameWidth())
                .frameHeight(alert.getFrameHeight())
                .bboxX(alert.getBoundingBox() == null ? null : alert.getBoundingBox().getX())
                .bboxY(alert.getBoundingBox() == null ? null : alert.getBoundingBox().getY())
                .bboxWidth(alert.getBoundingBox() == null ? null : alert.getBoundingBox().getWidth())
                .bboxHeight(alert.getBoundingBox() == null ? null : alert.getBoundingBox().getHeight())
                .build();
    }

    private AlertDto alert(String eventId) {
        AlertDto alert = new AlertDto();
        alert.setRobotId("robot-01");
        alert.setTimestamp(System.currentTimeMillis());
        alert.setDetectionConfidence(0.9);
        alert.setEventId(eventId);
        alert.setObjectType("person");
        return alert;
    }
    private EnvironmentPriorityCalculator defaultPriorityCalculator() {
        return new EnvironmentPriorityCalculator(25, 50, 0.2, 0, 1023, "adc");
    }

    @Test
    void delayedDetectionBeforeReassignmentIsSavedWithoutNewMission() {
        assertDetectionAssignment(-1L, null, true, Mission.MissionStatus.IN_PROGRESS, false);
    }

    @Test
    void detectionAtAssignmentBoundaryBelongsToCurrentMission() {
        assertDetectionAssignment(0L, 0L, true, Mission.MissionStatus.IN_PROGRESS, true);
    }

    @Test
    void newDetectionWithOldPositionDoesNotBelongToNewMission() {
        assertDetectionAssignment(1L, -1L, true, Mission.MissionStatus.IN_PROGRESS, false);
    }

    @Test
    void legacyAssignmentWithoutStartTimeDoesNotClaimDetection() {
        assertDetectionAssignment(1L, null, false, Mission.MissionStatus.IN_PROGRESS, false);
    }

    @Test
    void endedMissionDoesNotClaimDetection() {
        assertDetectionAssignment(1L, null, true, Mission.MissionStatus.COMPLETED, false);
        assertDetectionAssignment(1L, null, true, Mission.MissionStatus.ABORTED, false);
    }

    private void assertDetectionAssignment(long eventOffset, Long positionOffset, boolean hasAssignedAt,
                                           Mission.MissionStatus status, boolean attributed) {
        long assignedAt = System.currentTimeMillis() - 1000;
        Mission mission = Mission.builder().id(42L).status(status).build();
        Zone zone = Zone.builder().mission(mission).robotId("robot-01")
                .status(Zone.ZoneStatus.RUNNING)
                .assignedAt(hasAssignedAt ? java.time.LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(assignedAt), java.time.ZoneId.of("Asia/Seoul")) : null)
                .build();
        ZoneRepository zones = mock(ZoneRepository.class);
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc("robot-01", Zone.ZoneStatus.RUNNING))
                .thenReturn(Optional.of(zone));
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = service(marks, zones, webSocket);
        AlertDto dto = alert("evt-assignment");
        dto.setMissionId(999L);
        dto.setTimestamp(assignedAt + eventOffset);
        dto.setPositionMeasuredAt(positionOffset == null ? null : assignedAt + positionOffset);
        dto.setPosX(1.0);
        dto.setPosY(2.0);

        service.mark(dto);

        ArgumentCaptor<SurvivorMark> stored = ArgumentCaptor.forClass(SurvivorMark.class);
        verify(marks).saveAndFlush(stored.capture());
        assertEquals(attributed ? 42L : null, dto.getMissionId());
        assertEquals(attributed ? mission : null, stored.getValue().getMission());
        assertEquals(1.0, stored.getValue().getPosX()); // Preserve evidence on unattributed events.
        assertEquals("UNASSESSED", stored.getValue().getPriorityStatus());
        verify(webSocket).broadcastAlert(dto);
    }

    @Test
    void exactRetryRestoresStoredMissionInsteadOfClaimingCurrentMission() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = service(marks, zones, webSocket);
        AlertDto dto = alert("evt-old-mission");
        SurvivorMark previous = stored(dto);
        previous.setMission(Mission.builder().id(7L).build());
        when(marks.findByEventId(dto.getEventId())).thenReturn(Optional.of(previous));
        dto.setMissionId(42L);

        service.mark(dto);

        assertEquals(7L, dto.getMissionId());
        verify(webSocket).broadcastAlert(dto);
        verify(marks, never()).saveAndFlush(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void reassignmentWithinSameMissionDoesNotReuseEarlierEnvironment() {
        long assignedAt = System.currentTimeMillis() - 1000;
        ZoneRepository zones = mock(ZoneRepository.class);
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc("robot-01", Zone.ZoneStatus.RUNNING))
                .thenReturn(Optional.of(Zone.builder().robotId("robot-01")
                        .mission(Mission.builder().id(42L).status(Mission.MissionStatus.IN_PROGRESS).build())
                        .status(Zone.ZoneStatus.RUNNING).assignedAt(java.time.LocalDateTime.ofInstant(
                                java.time.Instant.ofEpochMilli(assignedAt), java.time.ZoneId.of("Asia/Seoul")))
                        .build()));
        for (boolean oldDhtOnly : new boolean[]{false, true}) {
            SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
            SensorRealtimeStore sensors = new SensorRealtimeStore();
            sensors.update(SensorBroadcastDto.builder().robotId("robot-01").missionId(42L)
                    .temperature(30.0).humidity(50.0)
                    .gas(SensorBroadcastDto.GasPayload.builder().level(511.5).unit("adc").build())
                    .measuredAt(assignedAt + (oldDhtOnly ? 1 : -1))
                    .environmentMeasuredAt(assignedAt - 1).receivedAt(System.currentTimeMillis()).build());
            SurvivorService service = new SurvivorService(marks, zones, mock(WebSocketPublisher.class),
                    new SurvivorMarkWriter(marks), sensors, defaultPriorityCalculator());
            AlertDto dto = alert("evt-reassigned");

            service.mark(dto);

            ArgumentCaptor<SurvivorMark> saved = ArgumentCaptor.forClass(SurvivorMark.class);
            verify(marks).saveAndFlush(saved.capture());
            assertEquals(42L, saved.getValue().getMission().getId());
            assertEquals("UNASSESSED", saved.getValue().getPriorityStatus());
            assertEquals(null, saved.getValue().getEnvironmentMeasuredAt());
        }
    }

    @Test
    void legacyDetectionInNewMissionIsNotSuppressedByPreviousMission() {
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        AlertDto dto = alert(null);
        Mission current = Mission.builder().id(42L).status(Mission.MissionStatus.IN_PROGRESS).build();
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc("robot-01", Zone.ZoneStatus.RUNNING))
                .thenReturn(Optional.of(Zone.builder().robotId("robot-01").mission(current)
                        .status(Zone.ZoneStatus.RUNNING)
                        .assignedAt(com.ares.time.StorageTime.now().minusSeconds(1)).build()));
        SurvivorMark prior = stored(dto);
        prior.setMission(Mission.builder().id(7L).build());
        when(marks.findTopByRobotIdOrderByDetectedAtDesc("robot-01")).thenReturn(Optional.of(prior));

        service(marks, zones, webSocket).mark(dto);

        verify(marks).saveAndFlush(org.mockito.ArgumentMatchers.any());
        assertEquals(42L, dto.getMissionId());
    }

}
