package com.ares.mqtt;

import com.ares.domain.dto.SensorDataDto;
import com.ares.domain.dto.RobotStatusSnapshotDto;
import com.ares.domain.entity.Robot;
import com.ares.domain.entity.SurvivorMark;
import com.ares.repository.RobotRepository;
import com.ares.repository.SurvivorMarkRepository;
import com.ares.repository.ZoneRepository;
import com.ares.service.SensorService;
import com.ares.service.SurvivorService;
import com.ares.service.SensorRealtimeStore;
import com.ares.service.EnvironmentPriorityCalculator;
import com.ares.service.SurvivorMarkWriter;
import com.ares.service.RobotCommandService;
import com.ares.service.RobotControlLeaseService;
import com.ares.service.RobotSafetyService;
import com.ares.service.RobotStatusService;
import com.ares.websocket.WebSocketPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.integration.IntegrationMessageHeaderAccessor;
import org.springframework.integration.acks.SimpleAcknowledgment;
import org.springframework.messaging.support.MessageBuilder;

import java.util.Optional;
import java.time.LocalDateTime;
import java.util.Map;

import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;

class MqttSubscriberTest {

    @Test
    void broadcastFailureLeavesAlertUnackedAndExactRetryBroadcastsThenAcknowledges() {
        long detectedAt = System.currentTimeMillis();
        SurvivorMarkRepository marks = mock(SurvivorMarkRepository.class);
        ZoneRepository zones = mock(ZoneRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorMark stored = SurvivorMark.builder()
                .eventId("evt-broadcast-retry")
                .robotId("robot-01")
                .detectedAt(java.time.LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(detectedAt),
                        java.time.ZoneId.of("Asia/Seoul")))
                .objectType("person")
                .detectionConfidence(0.9)
                .build();
        when(marks.findByEventId("evt-broadcast-retry"))
                .thenReturn(Optional.empty(), Optional.of(stored));
        doThrow(new IllegalStateException("STOMP unavailable"))
                .doNothing().when(webSocket).broadcastAlert(any());
        SurvivorService survivors = new SurvivorService(
                marks, zones, webSocket, new SurvivorMarkWriter(marks), new SensorRealtimeStore(), new EnvironmentPriorityCalculator(25, 50, 0.2, 0, 1023, "adc"));
        RobotRepository robots = mock(RobotRepository.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), mock(SensorService.class), survivors, robots);
        String payload = "{\"robotId\":\"robot-01\",\"eventId\":\"evt-broadcast-retry\"," +
                "\"timestamp\":" + detectedAt + ",\"objectType\":\"person\"," +
                "\"detectionConfidence\":0.9}";
        SimpleAcknowledgment firstAck = mock(SimpleAcknowledgment.class);
        SimpleAcknowledgment retryAck = mock(SimpleAcknowledgment.class);

        var first = MessageBuilder.withPayload(payload)
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/alert")
                .setHeader(IntegrationMessageHeaderAccessor.ACKNOWLEDGMENT_CALLBACK, firstAck)
                .build();
        var retry = MessageBuilder.withPayload(payload)
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/alert")
                .setHeader(IntegrationMessageHeaderAccessor.ACKNOWLEDGMENT_CALLBACK, retryAck)
                .build();

        assertThrows(IllegalStateException.class, () -> subscriber.handleMessage(first));
        verify(firstAck, never()).acknowledge();
        subscriber.handleMessage(retry);

        verify(retryAck).acknowledge();
        verify(marks, times(1)).saveAndFlush(any());
        verify(webSocket, times(2)).broadcastAlert(any());
    }

    @Test
    void propagatesTransientSensorFailureSoQosMessageCanBeRetried() {
        SensorService sensors = mock(SensorService.class);
        RobotRepository robots = mock(RobotRepository.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        when(sensors.process(any(SensorDataDto.class)))
                .thenThrow(new IllegalStateException("database unavailable"));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), sensors, mock(SurvivorService.class), robots);

        SimpleAcknowledgment acknowledgment = mock(SimpleAcknowledgment.class);
        var message = MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"timestamp\":"
                                + System.currentTimeMillis() + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors")
                .setHeader(IntegrationMessageHeaderAccessor.ACKNOWLEDGMENT_CALLBACK, acknowledgment)
                .build();

        assertThrows(IllegalStateException.class, () -> subscriber.handleMessage(message));
        verify(acknowledgment, never()).acknowledge();
    }

    @ParameterizedTest
    @ValueSource(strings = {"sensors", "alert"})
    void consumesRootNullJsonWithoutCallingDomainServices(String channel) {
        SensorService sensors = mock(SensorService.class);
        SurvivorService survivors = mock(SurvivorService.class);
        RobotRepository robots = mock(RobotRepository.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), sensors, survivors, robots);
        SimpleAcknowledgment acknowledgment = mock(SimpleAcknowledgment.class);

        subscriber.handleMessage(MessageBuilder.withPayload("null")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/" + channel)
                .setHeader(IntegrationMessageHeaderAccessor.ACKNOWLEDGMENT_CALLBACK, acknowledgment)
                .build());

        verify(acknowledgment).acknowledge();
        verifyNoInteractions(sensors, survivors);
        verify(robots, never()).touchAndRecoverOffline(any(), any(), any(), any());
    }

    @Test
    void consumesMalformedJsonWithoutCallingDomainServices() {
        SensorService sensors = mock(SensorService.class);
        RobotRepository robots = mock(RobotRepository.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), sensors, mock(SurvivorService.class), robots);

        subscriber.handleMessage(MessageBuilder.withPayload("{not-json")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors")
                .build());

        verify(sensors, never()).process(any());
    }

    @Test
    void acceptedFreshSensorUsesMeasuredAtForPersistedStatusTouch() {
        SensorService sensors = mock(SensorService.class);
        when(sensors.process(any(SensorDataDto.class))).thenReturn(true);
        RobotRepository robots = mock(RobotRepository.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        RobotStatusService statuses = mock(RobotStatusService.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        long measuredAt = System.currentTimeMillis();
        RobotStatusSnapshotDto snapshot = new RobotStatusSnapshotDto(
                "ROBOT_STATUS", "robot-01", "ONLINE", true,
                null, measuredAt, measuredAt);
        when(statuses.touchFromFreshSensor(eq("robot-01"), eq(measuredAt), any()))
                .thenReturn(snapshot);
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), sensors, mock(SurvivorService.class), robots,
                webSocket, mock(RobotCommandService.class), statuses);

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"timestamp\":" + measuredAt + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors")
                .build());

        verify(statuses).touchFromFreshSensor(eq("robot-01"), eq(measuredAt), any());
        verify(webSocket).broadcastRobotStatus("robot-01", snapshot.toMessage());
    }

    @Test
    void acceptsActualArduinoSensorShapeWithAccelZAndPostureSnapshot() {
        SensorService sensorService = mock(SensorService.class);
        RobotRepository robotRepository = mock(RobotRepository.class);
        when(robotRepository.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), sensorService, mock(SurvivorService.class), robotRepository);
        long timestamp = System.currentTimeMillis();
        String payload = """
                {"robotId":"robot-01","timestamp":%d,"millis":54321,
                 "gyro":{"gyroX":0.1,"gyroY":-0.2,"gyroZ":0.3,
                         "accelX":0.0,"accelY":0.1,"accelZ":9.80665,"speed":0.0},
                 "distance":{"front":42,"unit":"cm"},
                 "gas":{"level":120,"unit":"adc"},
                 "dht11":{"temperature":24.5,"humidity":51.0},
                 "posture":{"imuEnabled":true,"busFault":false,
                            "roll":1.25,"pitch":-2.5,"state":"ACTIVE",
                            "sampleAgeMs":4,"sequence":4294967295,
                            "sampleRateHz":100.0,"consecutiveFailures":0,
                            "compensationEnabled":true,"compensationState":"ACTIVE",
                            "compensationScale":0.75,"appliedRoll":1.5,
                            "appliedPitch":-1.0}}
                """.formatted(timestamp);

        subscriber.handleMessage(MessageBuilder.withPayload(payload)
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors")
                .build());

        ArgumentCaptor<SensorDataDto> captor = ArgumentCaptor.forClass(SensorDataDto.class);
        verify(sensorService).process(captor.capture());
        SensorDataDto decoded = captor.getValue();
        assertEquals(9.80665, decoded.getGyro().getAccelZ());
        assertNotNull(decoded.getPosture());
        assertEquals(true, decoded.getPosture().getImuEnabled());
        assertEquals(false, decoded.getPosture().getBusFault());
        assertEquals("ACTIVE", decoded.getPosture().getState());
        assertEquals(4_294_967_295L, decoded.getPosture().getSequence());
        assertEquals(true, decoded.getPosture().getCompensationEnabled());
        assertEquals("ACTIVE", decoded.getPosture().getCompensationState());
        assertEquals(0.75, decoded.getPosture().getCompensationScale());
    }

    @Test
    void reusesRegisteredRobotWhileProcessingSensorMessage() {
        SensorService sensorService = mock(SensorService.class);
        SurvivorService survivorService = mock(SurvivorService.class);
        RobotRepository robotRepository = mock(RobotRepository.class);
        Robot robot = Robot.builder().robotKey("robot-01")
                .status(Robot.RobotStatus.ERROR).build();
        when(robotRepository.findByRobotKey("robot-01")).thenReturn(Optional.of(robot));

        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), sensorService, survivorService, robotRepository);
        when(sensorService.process(any(SensorDataDto.class))).thenReturn(true);

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"timestamp\":"
                                + System.currentTimeMillis() + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors")
                .build());

        verify(robotRepository, times(1)).findByRobotKey("robot-01");
        verify(sensorService).process(any(SensorDataDto.class));
        verify(robotRepository).touchAndRecoverOffline(
                eq("robot-01"), eq(Robot.RobotStatus.OFFLINE),
                eq(Robot.RobotStatus.ONLINE), any(LocalDateTime.class));
        verify(robotRepository, never()).save(robot);
    }

    @Test
    void sensorAndAlertHeartbeatNeverOverwriteExplicitErrorStatus() {
        SensorService sensors = mock(SensorService.class);
        SurvivorService survivors = mock(SurvivorService.class);
        RobotRepository robots = mock(RobotRepository.class);
        Robot errorRobot = Robot.builder().robotKey("robot-01")
                .status(Robot.RobotStatus.ERROR).build();
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(errorRobot));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), sensors, survivors, robots);
        when(sensors.process(any(SensorDataDto.class))).thenReturn(true);

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"timestamp\":" +
                                System.currentTimeMillis() + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors")
                .build());
        subscriber.handleMessage(MessageBuilder.withPayload("{}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/alert")
                .build());

        verify(robots, times(1)).touchAndRecoverOffline(
                eq("robot-01"), eq(Robot.RobotStatus.OFFLINE),
                eq(Robot.RobotStatus.ONLINE), any(LocalDateTime.class));
        assertEquals(Robot.RobotStatus.ERROR, errorRobot.getStatus());
    }

    @Test
    void onlyFreshPiSensorAtomicallyRecoversOfflineRobot() {
        SensorService sensors = mock(SensorService.class);
        SurvivorService survivors = mock(SurvivorService.class);
        RobotRepository robots = mock(RobotRepository.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.OFFLINE).build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), sensors, survivors, robots);
        when(sensors.process(any(SensorDataDto.class))).thenReturn(true);
        long now = System.currentTimeMillis();

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"timestamp\":" + now + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors")
                .build());
        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"timestamp\":" + now
                                + ",\"detectionConfidence\":0.9}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/alert")
                .build());

        verify(robots, times(1)).touchAndRecoverOffline(
                eq("robot-01"), eq(Robot.RobotStatus.OFFLINE),
                eq(Robot.RobotStatus.ONLINE), any(LocalDateTime.class));
    }

    @Test
    void acceptedBacklogSensorDoesNotRecoverRobotLiveness() {
        SensorService sensors = mock(SensorService.class);
        RobotRepository robots = mock(RobotRepository.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").status(Robot.RobotStatus.OFFLINE).build()));
        when(sensors.process(any(SensorDataDto.class))).thenReturn(true);
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), sensors, mock(SurvivorService.class), robots);

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"timestamp\":"
                                + (System.currentTimeMillis() - 6_000L) + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors")
                .build());

        verify(robots, never()).touchAndRecoverOffline(any(), any(), any(), any());
    }

    @Test
    void forwardsRobotStatusToTheRobotSpecificWebSocketDestination() {
        SensorService sensorService = mock(SensorService.class);
        SurvivorService survivorService = mock(SurvivorService.class);
        RobotRepository robotRepository = mock(RobotRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        when(robotRepository.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), sensorService, survivorService, robotRepository, webSocket);

        long reportedAt = System.currentTimeMillis();
        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"status\":\"ONLINE\"," +
                                "\"hardwareReady\":true,\"reportedAt\":" + reportedAt + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/status")
                .build());

        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(webSocket).broadcastRobotStatus(eq("robot-01"), payload.capture());
        assertEquals("ROBOT_STATUS", payload.getValue().get("type"));
        assertEquals("ONLINE", payload.getValue().get("status"));
        assertEquals(true, payload.getValue().get("hardwareReady"));
        assertEquals(reportedAt, payload.getValue().get("reportedAt"));
    }

    @Test
    void rejectsEmptyCoercedOrStaleRobotStatusPayloads() {
        RobotRepository robots = mock(RobotRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), mock(SensorService.class), mock(SurvivorService.class),
                robots, webSocket);
        long now = System.currentTimeMillis();

        for (String payload : new String[]{
                "{}",
                "{\"status\":\"online\",\"hardwareReady\":true,\"reportedAt\":" + now + "}",
                "{\"status\":\"ONLINE\",\"hardwareReady\":\"true\",\"reportedAt\":" + now + "}",
                "{\"status\":\"ONLINE\",\"hardwareReady\":true,\"reportedAt\":\"" + now + "\"}",
                "{\"status\":\"ONLINE\",\"hardwareReady\":true,\"reportedAt\":" + (now - 301_000L) + "}"
        }) {
            subscriber.handleMessage(MessageBuilder.withPayload(payload)
                    .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/status")
                    .build());
        }

        verify(robots, never()).updateConnectionState(any(), any(), any());
        verify(webSocket, never()).broadcastRobotStatus(any(), any());
    }

    @Test
    void acceptsMinimalOfflineLastWillAndNormalizesMissingFields() {
        RobotRepository robots = mock(RobotRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), mock(SensorService.class), mock(SurvivorService.class),
                robots, webSocket);

        subscriber.handleMessage(MessageBuilder.withPayload("{\"status\":\"OFFLINE\"}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/status")
                .build());

        verify(robots).updateConnectionState(
                eq("robot-01"), eq(Robot.RobotStatus.OFFLINE), any(LocalDateTime.class));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(webSocket).broadcastRobotStatus(eq("robot-01"), payload.capture());
        assertEquals(false, payload.getValue().get("hardwareReady"));
        assertNotNull(payload.getValue().get("reportedAt"));
    }

    @Test
    void lastWillReceiptTimeDoesNotRejectClockSkewedReconnectStatus() {
        RobotRepository robots = mock(RobotRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        RobotStatusService statuses = mock(RobotStatusService.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        long clockSkewedReportedAt = System.currentTimeMillis() - 2_000L;
        RobotStatusSnapshotDto offline = new RobotStatusSnapshotDto(
                "ROBOT_STATUS", "robot-01", "OFFLINE", false,
                "MQTT_LWT", null, System.currentTimeMillis());
        RobotStatusSnapshotDto online = new RobotStatusSnapshotDto(
                "ROBOT_STATUS", "robot-01", "ONLINE", true,
                null, clockSkewedReportedAt, System.currentTimeMillis());
        when(statuses.applyOfflineLwt(eq("robot-01"),
                org.mockito.ArgumentMatchers.nullable(String.class), any()))
                .thenReturn(offline);
        when(statuses.applyReportedStatus(eq("robot-01"), eq(Robot.RobotStatus.ONLINE),
                eq(true), org.mockito.ArgumentMatchers.nullable(String.class),
                eq(clockSkewedReportedAt), any()))
                .thenReturn(new RobotStatusService.UpdateResult(true, online));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), mock(SensorService.class), mock(SurvivorService.class),
                robots, webSocket, mock(RobotCommandService.class), statuses);

        subscriber.handleMessage(MessageBuilder.withPayload("{\"status\":\"OFFLINE\"}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/status")
                .build());
        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"status\":\"ONLINE\",\"hardwareReady\":true,\"reportedAt\":"
                                + clockSkewedReportedAt + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/status")
                .build());

        verify(statuses).applyOfflineLwt(eq("robot-01"),
                org.mockito.ArgumentMatchers.nullable(String.class), any());
        verify(statuses).applyReportedStatus(eq("robot-01"), eq(Robot.RobotStatus.ONLINE),
                eq(true), org.mockito.ArgumentMatchers.nullable(String.class),
                eq(clockSkewedReportedAt), any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(webSocket, times(2)).broadcastRobotStatus(eq("robot-01"), payload.capture());
        assertEquals("ONLINE", payload.getAllValues().get(1).get("status"));
    }

    @Test
    void errorFailsClosedAndOlderOnlineStatusCannotOverwriteIt() {
        RobotRepository robots = mock(RobotRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), mock(SensorService.class), mock(SurvivorService.class),
                robots, webSocket);
        long now = System.currentTimeMillis();

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"status\":\"ERROR\",\"hardwareReady\":true,\"reportedAt\":"
                                + now + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/status")
                .build());
        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"status\":\"ONLINE\",\"hardwareReady\":true,\"reportedAt\":"
                                + (now - 1) + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/status")
                .build());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(webSocket, times(1)).broadcastRobotStatus(eq("robot-01"), payload.capture());
        assertEquals("ERROR", payload.getValue().get("status"));
        assertEquals(false, payload.getValue().get("hardwareReady"));
        verify(robots, times(1)).updateConnectionState(
                eq("robot-01"), any(Robot.RobotStatus.class), any(LocalDateTime.class));
    }

    @Test
    void forwardsReceivedThenAppliedForRegisteredPendingCommand() {
        RobotRepository robotRepository = mock(RobotRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), any())).thenReturn(true);
        RobotCommandService commands = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), mock(RobotSafetyService.class));
        commands.publishOrdered("robot-01", "WALK", 100L, "cmd-1");
        when(robotRepository.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), mock(SensorService.class), mock(SurvivorService.class),
                robotRepository, webSocket, commands);

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"commandId\":\"cmd-1\"," +
                                "\"issuedAt\":100,\"gait\":\"WALK\"," +
                                "\"status\":\"RECEIVED\",\"reportedAt\":120}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/command-result")
                .build());
        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"commandId\":\"cmd-1\"," +
                                "\"issuedAt\":100,\"gait\":\"WALK\"," +
                                "\"status\":\"APPLIED\",\"reportedAt\":125}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/command-result")
                .build());

        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(webSocket, times(2)).broadcastRobotStatus(eq("robot-01"), payload.capture());
        assertEquals("RECEIVED", payload.getAllValues().get(0).get("status"));
        assertEquals("APPLIED", payload.getAllValues().get(1).get("status"));
    }

    @Test
    void rejectsCommandResultWhosePayloadRobotIdDoesNotMatchTopic() {
        RobotRepository robots = mock(RobotRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        when(robots.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), any())).thenReturn(true);
        RobotCommandService commands = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), mock(RobotSafetyService.class));
        commands.publishOrdered("robot-01", "WALK", 100L, "cmd-1");
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), mock(SensorService.class), mock(SurvivorService.class),
                robots, webSocket, commands);

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"other-robot\",\"commandId\":\"cmd-1\"," +
                                "\"issuedAt\":100,\"gait\":\"WALK\",\"status\":\"RECEIVED\"}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/command-result")
                .build());

        verify(webSocket, never()).broadcastRobotStatus(any(), any());
    }

    @Test
    void rejectsCommandResultWithoutRequiredContractFields() {
        RobotRepository robotRepository = mock(RobotRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        when(robotRepository.findByRobotKey("robot-01")).thenReturn(Optional.of(
                Robot.builder().robotKey("robot-01").build()));
        MqttSubscriber subscriber = new MqttSubscriber(
                new ObjectMapper(), mock(SensorService.class), mock(SurvivorService.class),
                robotRepository, webSocket);

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"issuedAt\":100,\"gait\":\"WALK\",\"status\":\"UNKNOWN\"}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/command-result")
                .build());

        verify(webSocket, never()).broadcastRobotStatus(any(), any());
    }
}
