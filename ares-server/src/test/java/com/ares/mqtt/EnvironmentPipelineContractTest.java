package com.ares.mqtt;

import com.ares.controller.SurvivorController;
import com.ares.domain.dto.AlertDto;
import com.ares.domain.dto.SensorBroadcastDto;
import com.ares.domain.entity.Mission;
import com.ares.domain.entity.Robot;
import com.ares.domain.entity.SensorLog;
import com.ares.domain.entity.SurvivorMark;
import com.ares.domain.entity.Zone;
import com.ares.repository.RobotRepository;
import com.ares.repository.SensorLogRepository;
import com.ares.repository.SurvivorMarkRepository;
import com.ares.repository.ZoneRepository;
import com.ares.service.EnvironmentPriorityCalculator;
import com.ares.service.ResourceAccessService;
import com.ares.service.SensorRealtimeStore;
import com.ares.service.SensorService;
import com.ares.service.SurvivorMarkWriter;
import com.ares.service.SurvivorService;
import com.ares.websocket.WebSocketPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.support.MessageBuilder;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Exercises producer JSON through the real subscriber/services and the REST response.
 * Repositories and STOMP transport are isolated; no broker or physical device is used. */
class EnvironmentPipelineContractTest {

    @ParameterizedTest
    @ValueSource(strings = {"fresh", "missing", "legacy", "stale"})
    void preservesFreshOrExpiredDhtThroughSensorStorageDetectionAndRest(String mode) {
        boolean valuesPresent = !"missing".equals(mode);
        // Even an age accepted by the firmware may have expired by detection time.
        long dhtAge = "stale".equals(mode) ? 5000 : 2000;
        String ageField = "legacy".equals(mode) ? "" : ",\"sampleAgeMs\":"
                + (valuesPresent ? Long.toString(dhtAge) : "null");
        RobotRepository robots = mock(RobotRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        SensorLogRepository sensorLogs = mock(SensorLogRepository.class);
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        WebSocketPublisher websocket = mock(WebSocketPublisher.class);
        Mission mission = Mission.builder().id(42L).build();
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.ONLINE).build()));
        when(zones.findTopByRobotIdAndStatusOrderByIdDesc("robot-01", Zone.ZoneStatus.RUNNING))
                .thenReturn(Optional.of(Zone.builder().mission(mission)
                        .robotId("robot-01").status(Zone.ZoneStatus.RUNNING).build()));
        when(marks.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

        SensorRealtimeStore store = new SensorRealtimeStore();
        SensorService sensors = new SensorService(sensorLogs, zones, websocket, store);
        SurvivorService survivors = new SurvivorService(marks, zones, websocket,
                new SurvivorMarkWriter(marks), store,
                new EnvironmentPriorityCalculator(25, 50, 0.2, 0, 1023, "adc"));
        MqttSubscriber subscriber = new MqttSubscriber(new ObjectMapper(), sensors, survivors, robots);
        long detectedAt = System.currentTimeMillis() - 100;
        long measuredAt = detectedAt - 100;
        // Arduino's dht11 alias and ADC unit are preserved by the Pi publisher.
        String sensorJson = """
                {"robotId":"robot-01","timestamp":%d,
                 "dht11":{"temperature":%s,"humidity":%s%s},
                 "gas":{"level":360,"unit":"adc"},
                 "position":{"posX":1.5,"posY":-0.5,"heading":90}}
                """.formatted(measuredAt, valuesPresent ? "40" : "null", valuesPresent ? "60" : "null", ageField);
        subscriber.handleMessage(MessageBuilder.withPayload(sensorJson)
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors").build());

        ArgumentCaptor<SensorLog> savedSensor = ArgumentCaptor.forClass(SensorLog.class);
        verify(sensorLogs).saveAndFlush(savedSensor.capture());
        ArgumentCaptor<SensorBroadcastDto> broadcast = ArgumentCaptor.forClass(SensorBroadcastDto.class);
        verify(websocket).broadcastSensor(broadcast.capture());
        assertEquals(360.0, broadcast.getValue().getGas().getLevel());
        assertEquals("adc", broadcast.getValue().getGas().getUnit());
        assertEquals(valuesPresent ? 40.0 : null, savedSensor.getValue().getTemperature());
        assertEquals(valuesPresent ? 60.0 : null, broadcast.getValue().getHumidity());
        assertEquals(valuesPresent && !"legacy".equals(mode) ? measuredAt - dhtAge : null,
                broadcast.getValue().getEnvironmentMeasuredAt());

        // Jetson references this exact sensor message for its estimated location.
        String alertJson = """
                {"robotId":"robot-01","timestamp":%d,"eventId":"jetson-contract-event",
                 "objectType":"person","detectionConfidence":0.9,
                 "locationSource":"LATEST_SENSOR","positionMeasuredAt":%d,
                 "posX":1.5,"posY":-0.5,"heading":90,"estimated":true}
                """.formatted(detectedAt, measuredAt);
        subscriber.handleMessage(MessageBuilder.withPayload(alertJson)
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/alert").build());

        ArgumentCaptor<SurvivorMark> savedMark = ArgumentCaptor.forClass(SurvivorMark.class);
        verify(marks).saveAndFlush(savedMark.capture());
        verify(websocket).broadcastAlert(any(AlertDto.class));
        when(marks.findByMissionIdOrderByDetectedAtDesc(42L)).thenReturn(List.of(savedMark.getValue()));
        ResourceAccessService access = mock(ResourceAccessService.class);
        var response = new SurvivorController(marks, access).getSurvivorsByMission(42L, null).getFirst();
        verify(access).requireMissionAccess(null, 42L);
        assertEquals(42L, response.missionId());
        assertEquals(measuredAt, response.positionMeasuredAt());
        if ("fresh".equals(mode)) {
            assertEquals("SCORED", response.priorityStatus());
            assertEquals(78.7, response.priorityScore());
            assertEquals(40.0, response.environment().temperature());
            assertEquals(60.0, response.environment().humidity());
            assertEquals("adc", response.environment().gasUnit());
            assertEquals(measuredAt, response.environment().measuredAt());
            assertEquals(measuredAt - dhtAge, response.environment().dhtMeasuredAt());
            assertTrue(response.priorityModel().startsWith("ENVIRONMENT_HEURISTIC_V2:"));
        } else {
            assertEquals("UNASSESSED", response.priorityStatus());
            assertEquals(switch (mode) {
                case "missing" -> "MISSING_ENVIRONMENT";
                case "legacy" -> "MISSING_ENVIRONMENT_TIME";
                default -> "STALE_ENVIRONMENT";
            }, response.priorityReason());
            assertNull(response.priorityScore());
            assertNull(response.environment());
        }
    }
}
