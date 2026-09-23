package com.ares.controller;

import com.ares.time.StorageTime;

import com.ares.service.RobotCommandService;
import com.ares.service.RobotControlLeaseService;
import com.ares.domain.entity.Robot;
import com.ares.domain.entity.Zone;
import com.ares.repository.RobotRepository;
import com.ares.repository.ZoneRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.beans.factory.annotation.Value;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * React → 백엔드 → MQTT → 라즈베리파이 로봇 제어 명령
 * mock.enabled=false 일 때만 활성화 (Mock 중엔 실제 명령 불필요)
 */
@RestController
@RequestMapping("/api/robots/{robotId}/command")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "mock.enabled", havingValue = "false", matchIfMissing = true)
public class RobotCommandController {

    private static final long MAX_COMMAND_CLOCK_SKEW_MS = 30_000L;

    private static final Set<String> ALLOWED_GAITS = Set.of(
            "WALK",
            "BACKWARD",
            "TURN_LEFT",
            "TURN_RIGHT",
            "STRAFE_LEFT",
            "STRAFE_RIGHT",
            "MOVE_VECTOR:x,y",
            "STOP"
    );
    private static final Pattern CONTROL_SESSION_PATTERN =
            Pattern.compile("[A-Za-z0-9_-]{8,128}");
    private static final Pattern MOVE_VECTOR_PATTERN = Pattern.compile(
            "^MOVE_VECTOR:([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)),"
                    + "([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))$");

    private final RobotCommandService robotCommandService;
    private final RobotRepository robotRepository;
    private final ZoneRepository zoneRepository;
    private final RobotControlLeaseService controlLeaseService;

    @Value("${ares.command.safety-stop-timeout-ms:20000}")
    private long safetyStopTimeoutMillis = 20_000L;

    /**
     * 이동 명령: WALK/BACKWARD/TURN_LEFT/TURN_RIGHT/STRAFE_LEFT/STRAFE_RIGHT/
     * MOVE_VECTOR:x,y/STOP. 벡터는 planner 좌표계(-X=카메라 전진, -Y=카메라 왼쪽)이며 크기 1 이하이다.
     */
    @PostMapping("/move")
    public ResponseEntity<?> sendMoveCommand(
            @PathVariable String robotId,
            @RequestBody Map<String, Object> command,
            Authentication authentication) {
        if (robotId == null || robotId.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "robotId is required"));
        }
        Robot robot = robotRepository.findByRobotKey(robotId).orElse(null);
        if (robot == null) {
            return ResponseEntity.notFound().build();
        }
        if (!canControl(robotId, authentication)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Robot is not assigned to this operator"));
        }

        String gait = normalizeGait(extractCommand(command));
        if (gait == null) {
            return ResponseEntity
                    .status(HttpStatus.BAD_REQUEST)
                    .body(Map.of(
                            "error", "Invalid robot command",
                            "allowed", ALLOWED_GAITS
                    ));
        }
        String controlSession = command == null ? null : String.valueOf(command.get("controlSession"));
        if (controlSession == null || !CONTROL_SESSION_PATTERN.matcher(controlSession).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Valid controlSession is required"));
        }
        Long issuedAt = extractIssuedAt(command);
        if (issuedAt == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "issuedAt is required"));
        }
        Object rawCommandId = command == null ? null : command.get("commandId");
        String commandId = rawCommandId == null ? null : String.valueOf(rawCommandId);
        if (commandId != null && !CONTROL_SESSION_PATTERN.matcher(commandId).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Valid commandId is required"));
        }
        long now = System.currentTimeMillis();
        if (issuedAt < now - MAX_COMMAND_CLOCK_SKEW_MS
                || issuedAt > now + MAX_COMMAND_CLOCK_SKEW_MS) {
            return ResponseEntity.badRequest().body(Map.of("error", "issuedAt is outside the allowed clock window"));
        }
        if (!"STOP".equals(gait) && (robot.getStatus() != Robot.RobotStatus.ONLINE
                || !robot.isHardwareReady()
                || robot.isMovementInhibited()
                || robot.getLastSeenAt() == null
                || robot.getLastSeenAt().isBefore(
                        StorageTime.now().minusSeconds(5)))) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "Robot is not recently ready or is safety-locked"));
        }
        if ("STOP".equals(gait)) {
            if (!controlLeaseService.isOwner(robotId, authentication.getName(), controlSession)) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(Map.of("error", "Another browser tab owns robot control"));
            }
        } else if (!controlLeaseService.acquireOrRenew(
                robotId, authentication.getName(), controlSession)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "Another browser tab owns robot control"));
        }
        RobotCommandService.PublishResult result =
                robotCommandService.publishOrdered(robotId, gait, issuedAt, commandId);
        if (result == RobotCommandService.PublishResult.STALE) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("sent", false, "error", "Stale robot command"));
        }
        if (result == RobotCommandService.PublishResult.SAFETY_STOP_PENDING) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("sent", false,
                            "error", "Safety STOP is pending or must be retried; only STOP is allowed"));
        }
        if (result == RobotCommandService.PublishResult.BROKER_UNAVAILABLE) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("sent", false, "error", "MQTT broker unavailable"));
        }
        if ("STOP".equals(gait)) {
            controlLeaseService.release(robotId, authentication.getName(), controlSession);
        }
        commandId = robotCommandService.commandIdFor(robotId, issuedAt);
        return ResponseEntity.ok(Map.of(
                "sent", true, "gait", gait, "issuedAt", issuedAt,
                "commandId", commandId == null ? "" : commandId));
    }

    /**
     * 긴급 정지
     */
    @PostMapping("/stop")
    public ResponseEntity<?> emergencyStop(@PathVariable String robotId, Authentication authentication) {
        if (robotId == null || robotId.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "robotId is required"));
        }
        if (!robotRepository.existsByRobotKey(robotId)) return ResponseEntity.notFound().build();
        if (!canControl(robotId, authentication)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        RobotCommandService.StopOutcome outcome =
                robotCommandService.emergencyStopAndAwaitOutcome(robotId, safetyStopTimeoutMillis);
        RobotCommandService.StopResult stopResult = outcome.result();
        if (stopResult != RobotCommandService.StopResult.APPLIED) {
            HttpStatus status = stopResult == RobotCommandService.StopResult.TIMEOUT
                    ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.SERVICE_UNAVAILABLE;
            return ResponseEntity.status(status).body(Map.of(
                    "sent", false,
                    "error", "Safety STOP was not applied; movement remains inhibited",
                    "result", stopResult.name()));
        }
        controlLeaseService.forceRelease(robotId);
        String commandId = outcome.commandId();
        return ResponseEntity.ok(Map.of(
                "sent", true, "gait", "STOP",
                "commandId", commandId == null ? "" : commandId,
                "result", stopResult.name()));
    }

    private Object extractCommand(Map<String, Object> command) {
        if (command == null) {
            return null;
        }

        for (String key : new String[]{"gait", "command", "action", "direction"}) {
            Object value = command.get(key);
            if (value != null) {
                return value;
            }
        }

        return null;
    }

    private Long extractIssuedAt(Map<String, Object> command) {
        if (command == null) return null;
        Object value = command.get("issuedAt");
        try {
            return value == null ? null : new BigDecimal(value.toString()).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    private boolean canControl(String robotId, Authentication authentication) {
        if (authentication == null) return false;
        boolean admin = authentication.getAuthorities().stream()
                .anyMatch(authority -> authority.getAuthority().equals("ROLE_ADMIN"));
        return admin || zoneRepository.existsByRobotIdAndOperatorAndStatus(
                robotId, authentication.getName(), Zone.ZoneStatus.RUNNING);
    }

    private String normalizeGait(Object rawCommand) {
        if (rawCommand == null) {
            return null;
        }

        String value = rawCommand.toString().trim().toUpperCase(Locale.ROOT);
        value = switch (value) {
            case "FORWARD", "W" -> "WALK";
            case "BACK", "REVERSE", "S" -> "BACKWARD";
            case "LEFT", "A" -> "TURN_LEFT";
            case "RIGHT", "D" -> "TURN_RIGHT";
            case "STRAFE_LEFT", "Q" -> "MOVE_VECTOR:0.000,-1.000";
            case "STRAFE_RIGHT", "E" -> "MOVE_VECTOR:0.000,1.000";
            case "IDLE", "EMERGENCY_STOP" -> "STOP";
            default -> value;
        };

        if (Set.of("WALK", "BACKWARD", "TURN_LEFT", "TURN_RIGHT", "STOP")
                .contains(value)) {
            return value;
        }
        var matcher = MOVE_VECTOR_PATTERN.matcher(value);
        if (!matcher.matches()) return null;
        try {
            double x = Double.parseDouble(matcher.group(1));
            double y = Double.parseDouble(matcher.group(2));
            double magnitude = Math.hypot(x, y);
            if (!Double.isFinite(magnitude) || magnitude < 0.05 || magnitude > 1.000001) {
                return null;
            }
            // Quantization must preserve the accepted magnitude range on the Pi.
            // Use the same signed thousandths and tie-breaking as gait.py.
            int[] milli = {
                    (int) Math.copySign(Math.floor(Math.abs(x) * 1000 + 0.5), x),
                    (int) Math.copySign(Math.floor(Math.abs(y) * 1000 + 0.5), y)
            };
            int squared = milli[0] * milli[0] + milli[1] * milli[1];
            while (squared < 2500 || squared > 1_000_000) {
                int axis = Math.abs(milli[0]) >= Math.abs(milli[1]) ? 0 : 1;
                int direction = milli[axis] >= 0 ? 1 : -1;
                milli[axis] += squared < 2500 ? direction : -direction;
                squared = milli[0] * milli[0] + milli[1] * milli[1];
            }
            return String.format(Locale.ROOT, "MOVE_VECTOR:%.3f,%.3f",
                    milli[0] / 1000.0, milli[1] / 1000.0);
        } catch (NumberFormatException exception) {
            return null;
        }
    }
}
