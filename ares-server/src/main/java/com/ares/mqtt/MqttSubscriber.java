package com.ares.mqtt;

import com.ares.time.StorageTime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.ares.domain.dto.AlertDto;
import com.ares.domain.dto.SensorDataDto;
import com.ares.domain.dto.RobotStatusSnapshotDto;
import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import com.ares.service.SensorService;
import com.ares.service.SurvivorService;
import com.ares.service.RobotCommandService;
import com.ares.service.RobotStatusService;
import com.ares.websocket.WebSocketPublisher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.Message;
import org.springframework.integration.StaticMessageHeaderAccessor;
import org.springframework.integration.acks.SimpleAcknowledgment;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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
    private final RobotStatusService robotStatusService;
    private final ConcurrentHashMap<String, Long> latestStatusAt = new ConcurrentHashMap<>();

    public MqttSubscriber(ObjectMapper objectMapper, SensorService sensorService,
                          SurvivorService survivorService, RobotRepository robotRepository) {
        this(objectMapper, sensorService, survivorService, robotRepository, null, null, null);
    }

    public MqttSubscriber(ObjectMapper objectMapper, SensorService sensorService,
                          SurvivorService survivorService, RobotRepository robotRepository,
                          WebSocketPublisher webSocketPublisher) {
        this(objectMapper, sensorService, survivorService, robotRepository,
                webSocketPublisher, null, null);
    }

    public MqttSubscriber(ObjectMapper objectMapper, SensorService sensorService,
                          SurvivorService survivorService, RobotRepository robotRepository,
                          WebSocketPublisher webSocketPublisher,
                          RobotCommandService robotCommandService) {
        this(objectMapper, sensorService, survivorService, robotRepository,
                webSocketPublisher, robotCommandService, null);
    }

    @Autowired
    public MqttSubscriber(ObjectMapper objectMapper, SensorService sensorService,
                          SurvivorService survivorService, RobotRepository robotRepository,
                          WebSocketPublisher webSocketPublisher,
                          RobotCommandService robotCommandService,
                          RobotStatusService robotStatusService) {
        this.objectMapper = objectMapper;
        this.sensorService = sensorService;
        this.survivorService = survivorService;
        this.robotRepository = robotRepository;
        this.webSocketPublisher = webSocketPublisher;
        this.robotCommandService = robotCommandService;
        this.robotStatusService = robotStatusService;
    }

    @ServiceActivator(inputChannel = "mqttInboundChannel")
    public void handleMessage(Message<?> message) {
        String topic = (String) message.getHeaders().get(MqttHeaders.RECEIVED_TOPIC);
        String payload = (String) message.getPayload();

        log.debug("MQTT 수신 | topic: {} | payload: {}", topic, payload);
        if (topic == null || payload == null || payload.length() > MAX_PAYLOAD_LENGTH) {
            log.warn("MQTT 메시지 거부 | topic: {} | payloadLength: {}",
                    topic, payload == null ? 0 : payload.length());
            acknowledge(message);
            return;
        }

        try {
            String topicRobotId = extractRobotId(topic);
            Robot robot = robotRepository.findByRobotKey(topicRobotId).orElse(null);
            if (robot == null) {
                log.warn("미등록 로봇 MQTT 메시지 무시 | robotId: {}", topicRobotId);
                acknowledge(message);
                return;
            }
            if (topic.endsWith("/sensors")) {
                SensorDataDto sensorData = objectMapper.readValue(payload, SensorDataDto.class);
                if (sensorData == null) {
                    throw new IllegalArgumentException("센서 payload는 JSON 객체여야 합니다.");
                }
                if (!topicRobotId.equals(sensorData.getRobotId())) {
                    log.warn(
                            "센서 robotId 보정 | payload: {} | topic: {}",
                            sensorData.getRobotId(),
                            topicRobotId
                    );
                    sensorData.setRobotId(topicRobotId);
                }
                sensorService.process(sensorData);
                // A DB-idempotent QoS retry may return "already stored" while the prior
                // status touch failed. Any validated, fresh Pi sample can safely refresh
                // liveness; backlog samples still cannot.
                if (isFreshLivenessSensor(sensorData)) {
                    touchRobotFromSensor(robot, sensorData.getTimestamp());
                }
            } else if (topic.endsWith("/alert")) {
                AlertDto alert = objectMapper.readValue(payload, AlertDto.class);
                if (alert == null) {
                    throw new IllegalArgumentException("탐지 payload는 JSON 객체여야 합니다.");
                }
                alert.setRobotId(topicRobotId);
                survivorService.mark(alert);
            } else if (topic.endsWith("/status")) {
                handleStatus(robot, payload);
            } else if (topic.endsWith("/command-result")) {
                handleCommandResult(topicRobotId, payload);
            }
            acknowledge(message);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            // Invalid device input is a poison message: log and consume it so the broker does
            // not redeliver the same malformed payload forever.
            log.warn("MQTT 메시지 검증 실패 | topic: {} | {}", topic, e.getMessage());
            acknowledge(message);
        } catch (RuntimeException e) {
            // Infrastructure/DB failures must escape the adapter. Acknowledging them here would
            // permanently lose a QoS 1 event after the transaction was rolled back.
            log.error("MQTT 처리 일시 실패 | topic: {} | {}", topic, e.getMessage(), e);
            throw e;
        } catch (Exception e) {
            log.error("MQTT 처리 실패 | topic: {} | {}", topic, e.getMessage(), e);
            throw new IllegalStateException("MQTT 메시지를 처리하지 못했습니다.", e);
        }
    }

    private void acknowledge(Message<?> message) {
        SimpleAcknowledgment acknowledgment =
                StaticMessageHeaderAccessor.getAcknowledgment(message);
        if (acknowledgment != null) acknowledgment.acknowledge();
    }

    private void handleStatus(Robot robot, String payload) throws JsonProcessingException {
            JsonNode node = objectMapper.readTree(payload);
            if (node == null || !node.isObject()
                    || !node.hasNonNull("status") || !node.get("status").isTextual()) {
                throw new IllegalArgumentException("status가 없는 상태 payload입니다.");
            }
            Robot.RobotStatus status = Robot.RobotStatus.valueOf(node.get("status").textValue());
            boolean offlineLwt = status == Robot.RobotStatus.OFFLINE;
            if ((!offlineLwt || node.has("hardwareReady"))
                    && (!node.has("hardwareReady") || !node.get("hardwareReady").isBoolean())) {
                throw new IllegalArgumentException("hardwareReady는 boolean이어야 합니다.");
            }
            if ((!offlineLwt || node.has("reportedAt"))
                    && (!node.has("reportedAt") || !node.get("reportedAt").isIntegralNumber()
                    || !node.get("reportedAt").canConvertToLong())) {
                throw new IllegalArgumentException("reportedAt은 epoch milliseconds여야 합니다.");
            }
            long now = System.currentTimeMillis();
            long reportedAt = now;
            if (node.has("reportedAt")) {
                reportedAt = node.get("reportedAt").longValue();
                if (reportedAt < now - 300_000L || reportedAt > now + 60_000L) {
                    throw new IllegalArgumentException("reportedAt이 허용 범위를 벗어났습니다.");
                }
            }
            if (status == Robot.RobotStatus.ONLINE
                    && (!node.has("hardwareReady") || !node.get("hardwareReady").booleanValue())) {
                throw new IllegalArgumentException("ONLINE은 hardwareReady=true여야 합니다.");
            }
            Long previousStatusAt = latestStatusAt.get(robot.getRobotKey());
            if (previousStatusAt != null && reportedAt <= previousStatusAt) {
                log.debug("역순 또는 중복 상태 폐기 | robotId: {} | reportedAt: {}",
                        robot.getRobotKey(), reportedAt);
                return;
            }
            LocalDateTime receivedAt = StorageTime.now();
            if (robotStatusService != null) {
                if (offlineLwt) {
                    RobotStatusSnapshotDto snapshot = robotStatusService.applyOfflineLwt(
                            robot.getRobotKey(), textOrNull(node, "reason"), receivedAt);
                    broadcastStatusSnapshot(snapshot);
                } else {
                    RobotStatusService.UpdateResult update =
                            robotStatusService.applyReportedStatus(
                                    robot.getRobotKey(), status,
                                    node.get("hardwareReady").booleanValue(),
                                    textOrNull(node, "reason"), reportedAt, receivedAt);
                    if (update.accepted()) broadcastStatusSnapshot(update.snapshot());
                }
                return;
            }
            robotRepository.updateConnectionState(robot.getRobotKey(), status, receivedAt);
            // LWT has no producer timestamp. Never mix backend receipt time into the
            // device ordering watermark used after reconnect.
            if (node.has("reportedAt")) {
                latestStatusAt.merge(robot.getRobotKey(), reportedAt, Math::max);
            }
            broadcastStatus(robot.getRobotKey(), node, status.name());
    }

    private boolean isFreshLivenessSensor(SensorDataDto sensor) {
        long age = System.currentTimeMillis() - sensor.getTimestamp();
        return age >= -5_000L && age <= 5_000L;
    }

    private void touchRobotFromSensor(Robot robot, long measuredAt) {
        if (robotStatusService != null) {
            RobotStatusSnapshotDto snapshot = robotStatusService.touchFromFreshSensor(
                    robot.getRobotKey(), measuredAt, StorageTime.now());
            broadcastStatusSnapshot(snapshot);
            return;
        }
        robotRepository.touchAndRecoverOffline(
                robot.getRobotKey(), Robot.RobotStatus.OFFLINE,
                Robot.RobotStatus.ONLINE, StorageTime.now());
        Robot.RobotStatus fallback = robot.getStatus() == Robot.RobotStatus.OFFLINE
                ? Robot.RobotStatus.ONLINE : robot.getStatus();
        if (fallback == null) fallback = Robot.RobotStatus.ONLINE;
        // The atomic UPDATE above converts OFFLINE to ONLINE and preserves ERROR.
        // The already-loaded entity is therefore sufficient; avoid one SELECT for
        // every accepted sensor heartbeat.
        broadcastCurrentSensorStatus(robot.getRobotKey(), fallback);
    }

    private void broadcastCurrentSensorStatus(String robotId, Robot.RobotStatus status) {
        if (webSocketPublisher == null) return;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", "ROBOT_STATUS");
        result.put("robotId", robotId);
        result.put("status", status.name());
        result.put("hardwareReady", status == Robot.RobotStatus.ONLINE);
        result.put("reportedAt", System.currentTimeMillis());
        webSocketPublisher.broadcastRobotStatus(robotId, result);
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
        // OFFLINE/ERROR must always fail closed even if a malformed publisher
        // accidentally includes hardwareReady=true.
        result.put("hardwareReady", "ONLINE".equals(status)
                && node.has("hardwareReady") && node.get("hardwareReady").booleanValue());
        if (node.hasNonNull("reason")) result.put("reason", node.get("reason").asText());
        result.put("reportedAt", node.has("reportedAt") && node.get("reportedAt").canConvertToLong()
                ? node.get("reportedAt").longValue() : System.currentTimeMillis());
        webSocketPublisher.broadcastRobotStatus(robotId, result);
    }

    private void broadcastStatusSnapshot(RobotStatusSnapshotDto snapshot) {
        if (webSocketPublisher == null || snapshot == null) return;
        webSocketPublisher.broadcastRobotStatus(snapshot.robotId(), snapshot.toMessage());
    }

    private String textOrNull(JsonNode node, String field) {
        return node.hasNonNull(field) && node.get(field).isTextual()
                ? node.get(field).textValue() : null;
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
