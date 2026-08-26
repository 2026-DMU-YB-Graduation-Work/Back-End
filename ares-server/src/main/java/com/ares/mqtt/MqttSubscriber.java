package com.ares.mqtt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ares.domain.dto.AlertDto;
import com.ares.domain.dto.SensorDataDto;
import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import com.ares.service.SensorService;
import com.ares.service.SurvivorService;
import com.ares.service.RobotCommandService;
import com.ares.websocket.WebSocketPublisher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Slf4j
@Component
// Mock 모드일 때는 MQTT 수신을 비활성화 (브로커 없으면 연결 에러 방지)
@ConditionalOnProperty(name = "mock.enabled", havingValue = "false", matchIfMissing = true)
public class MqttSubscriber {

    private static final int MAX_PAYLOAD_LENGTH = 64 * 1024;

    private final ObjectMapper objectMapper;
    private final SensorService sensorService;
    private final SurvivorService survivorService;
    private final RobotRepository robotRepository;
    private final WebSocketPublisher webSocketPublisher;
    private final RobotCommandService robotCommandService;

    public MqttSubscriber(ObjectMapper objectMapper, SensorService sensorService,
                          SurvivorService survivorService, RobotRepository robotRepository) {
        this(objectMapper, sensorService, survivorService, robotRepository, null, null);
    }

    public MqttSubscriber(ObjectMapper objectMapper, SensorService sensorService,
                          SurvivorService survivorService, RobotRepository robotRepository,
                          WebSocketPublisher webSocketPublisher) {
        this(objectMapper, sensorService, survivorService, robotRepository,
                webSocketPublisher, null);
    }

    @Autowired
    public MqttSubscriber(ObjectMapper objectMapper, SensorService sensorService,
                          SurvivorService survivorService, RobotRepository robotRepository,
                          WebSocketPublisher webSocketPublisher,
                          RobotCommandService robotCommandService) {
        this.objectMapper = objectMapper;
        this.sensorService = sensorService;
        this.survivorService = survivorService;
        this.robotRepository = robotRepository;
        this.webSocketPublisher = webSocketPublisher;
        this.robotCommandService = robotCommandService;
    }

    @ServiceActivator(inputChannel = "mqttInboundChannel")
    @Transactional
    public void handleMessage(Message<?> message) {
        String topic = (String) message.getHeaders().get(MqttHeaders.RECEIVED_TOPIC);
        String payload = (String) message.getPayload();

        log.debug("MQTT 수신 | topic: {} | payload: {}", topic, payload);
        if (topic == null || payload == null || payload.length() > MAX_PAYLOAD_LENGTH) {
            log.warn("MQTT 메시지 거부 | topic: {} | payloadLength: {}",
                    topic, payload == null ? 0 : payload.length());
            return;
        }

        try {
            String topicRobotId = extractRobotId(topic);
            Robot robot = robotRepository.findByRobotKey(topicRobotId).orElse(null);
            if (robot == null) {
                log.warn("미등록 로봇 MQTT 메시지 무시 | robotId: {}", topicRobotId);
                return;
            }
            if (topic.endsWith("/sensors")) {
                SensorDataDto sensorData = objectMapper.readValue(payload, SensorDataDto.class);
                if (!topicRobotId.equals(sensorData.getRobotId())) {
                    log.warn(
                            "센서 robotId 보정 | payload: {} | topic: {}",
                            sensorData.getRobotId(),
                            topicRobotId
                    );
                    sensorData.setRobotId(topicRobotId);
                }
                sensorService.process(sensorData);
                touchRobot(robot);
            } else if (topic.endsWith("/alert")) {
                AlertDto alert = objectMapper.readValue(payload, AlertDto.class);
                alert.setRobotId(topicRobotId);
                survivorService.mark(alert);
                touchRobot(robot);
            } else if (topic.endsWith("/status")) {
                handleStatus(robot, payload);
            } else if (topic.endsWith("/command-result")) {
                handleCommandResult(topicRobotId, payload);
            }
        } catch (Exception e) {
            log.error("MQTT 처리 오류 | topic: {} | {}", topic, e.getMessage(), e);
        }
    }

    private void handleStatus(Robot robot, String payload) {
        try {
            JsonNode node = objectMapper.readTree(payload);
            Robot.RobotStatus status = node.hasNonNull("status")
                    ? Robot.RobotStatus.valueOf(node.get("status").asText())
                    : Robot.RobotStatus.ONLINE;
            LocalDateTime receivedAt = LocalDateTime.now();
            robotRepository.updateConnectionState(robot.getRobotKey(), status, receivedAt);
            broadcastStatus(robot.getRobotKey(), node, status.name());
        } catch (Exception e) {
            log.error("상태 업데이트 실패 | robotId: {}", robot.getRobotKey(), e);
        }
    }

    private void touchRobot(Robot robot) {
        // A selective update prevents a stale entity from overwriting a concurrent
        // mission assignment's usageStatus.
        robotRepository.updateLastSeenAt(robot.getRobotKey(), LocalDateTime.now());
    }

    private void handleCommandResult(String robotId, String payload) throws Exception {
        JsonNode node = objectMapper.readTree(payload);
        String payloadRobotId = requiredText(node, "robotId");
        if (!robotId.equals(payloadRobotId)) {
            throw new IllegalArgumentException("command result robotId가 topic과 일치하지 않습니다.");
        }
        String commandId = requiredText(node, "commandId");
        String gait = requiredText(node, "gait");
        String status = requiredText(node, "status");
        if (!Set.of("RECEIVED", "APPLIED", "FAILED").contains(status)) {
            throw new IllegalArgumentException("지원하지 않는 command result 상태입니다.");
        }
        if (!node.has("issuedAt") || !node.get("issuedAt").canConvertToLong()) {
            throw new IllegalArgumentException("command result issuedAt이 없습니다.");
        }

        long issuedAt = node.get("issuedAt").longValue();
        if (robotCommandService == null || !robotCommandService.acceptCommandResult(
                robotId, commandId, issuedAt, gait, status)) {
            log.warn("미확인 또는 잘못된 command result 무시 | robotId: {} | commandId: {} | status: {}",
                    robotId, commandId, status);
            return;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", "COMMAND_RESULT");
        result.put("robotId", robotId);
        result.put("commandId", commandId);
        result.put("issuedAt", issuedAt);
        result.put("gait", gait);
        result.put("status", status);
        if (node.hasNonNull("reason")) result.put("reason", node.get("reason").asText());
        result.put("reportedAt", node.has("reportedAt") && node.get("reportedAt").canConvertToLong()
                ? node.get("reportedAt").longValue() : System.currentTimeMillis());
        if (webSocketPublisher != null) webSocketPublisher.broadcastRobotStatus(robotId, result);
    }

    private void broadcastStatus(String robotId, JsonNode node, String status) {
        if (webSocketPublisher == null) return;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", "ROBOT_STATUS");
        result.put("robotId", robotId);
        result.put("status", status);
        if (node.has("hardwareReady")) result.put("hardwareReady", node.get("hardwareReady").asBoolean());
        if (node.hasNonNull("reason")) result.put("reason", node.get("reason").asText());
        result.put("reportedAt", node.has("reportedAt") && node.get("reportedAt").canConvertToLong()
                ? node.get("reportedAt").longValue() : System.currentTimeMillis());
        webSocketPublisher.broadcastRobotStatus(robotId, result);
    }

    private String requiredText(JsonNode node, String field) {
        if (!node.hasNonNull(field) || !node.get(field).isTextual()
                || node.get(field).asText().isBlank()) {
            throw new IllegalArgumentException("command result " + field + "이 없습니다.");
        }
        return node.get(field).asText();
    }

    private String extractRobotId(String topic) {
        String[] parts = topic.split("/");
        return parts.length >= 2 ? parts[1] : "unknown";
    }
}
