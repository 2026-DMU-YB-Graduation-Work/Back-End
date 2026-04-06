package com.ares.controller;

import com.ares.mqtt.MqttPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * React → 백엔드 → MQTT → 라즈베리파이 로봇 제어 명령
 * mock.enabled=false 일 때만 활성화 (Mock 중엔 실제 명령 불필요)
 */
@RestController
@RequestMapping("/api/robots/{robotId}/command")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
@ConditionalOnProperty(name = "mock.enabled", havingValue = "false", matchIfMissing = true)
public class RobotCommandController {

    private final MqttPublisher mqttPublisher;

    /**
     * 이동 명령: { "gait": "WALK" | "STOP" | "TURN_LEFT" | "TURN_RIGHT" }
     */
    @PostMapping("/move")
    public ResponseEntity<?> sendMoveCommand(
            @PathVariable String robotId,
            @RequestBody Map<String, Object> command) {
        mqttPublisher.publish(robotId, command);
        return ResponseEntity.ok(Map.of("sent", true, "command", command));
    }

    /**
     * 긴급 정지
     */
    @PostMapping("/stop")
    public ResponseEntity<?> emergencyStop(@PathVariable String robotId) {
        Map<String, Object> cmd = Map.of("gait", "STOP", "emergency", true);
        mqttPublisher.publish(robotId, cmd);
        return ResponseEntity.ok(Map.of("sent", true));
    }
}