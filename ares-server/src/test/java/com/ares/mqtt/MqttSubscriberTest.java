package com.ares.mqtt;

import com.ares.domain.dto.SensorDataDto;
import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import com.ares.service.SensorService;
import com.ares.service.SurvivorService;
import com.ares.service.RobotCommandService;
import com.ares.service.RobotControlLeaseService;
import com.ares.websocket.WebSocketPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.support.MessageBuilder;

import java.util.Optional;
import java.time.LocalDateTime;
import java.util.Map;

import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MqttSubscriberTest {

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

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"timestamp\":1}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors")
                .build());

        verify(robotRepository, times(1)).findByRobotKey("robot-01");
        verify(sensorService).process(any(SensorDataDto.class));
        verify(robotRepository).updateLastSeenAt(
                eq("robot-01"), any(LocalDateTime.class));
        verify(robotRepository, never()).updateConnectionState(
                eq("robot-01"), any(), any(LocalDateTime.class));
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

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"timestamp\":" +
                                System.currentTimeMillis() + "}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/sensors")
                .build());
        subscriber.handleMessage(MessageBuilder.withPayload("{}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/alert")
                .build());

        verify(robots, times(2)).updateLastSeenAt(
                eq("robot-01"), any(LocalDateTime.class));
        verify(robots, never()).updateConnectionState(
                eq("robot-01"), any(), any(LocalDateTime.class));
        assertEquals(Robot.RobotStatus.ERROR, errorRobot.getStatus());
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

        subscriber.handleMessage(MessageBuilder.withPayload(
                        "{\"robotId\":\"robot-01\",\"status\":\"ONLINE\"," +
                                "\"hardwareReady\":true,\"reportedAt\":123}")
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "hexapod/robot-01/status")
                .build());

        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(webSocket).broadcastRobotStatus(eq("robot-01"), payload.capture());
        assertEquals("ROBOT_STATUS", payload.getValue().get("type"));
        assertEquals("ONLINE", payload.getValue().get("status"));
        assertEquals(true, payload.getValue().get("hardwareReady"));
        assertEquals(123L, payload.getValue().get("reportedAt"));
    }

    @Test
    void forwardsReceivedThenAppliedForRegisteredPendingCommand() {
        RobotRepository robotRepository = mock(RobotRepository.class);
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), any())).thenReturn(true);
        RobotCommandService commands = new RobotCommandService(
                mqtt, new RobotControlLeaseService());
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
        RobotCommandService commands = new RobotCommandService(mqtt, new RobotControlLeaseService());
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
