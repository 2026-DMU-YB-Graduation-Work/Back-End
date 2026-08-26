package com.ares.service;

import com.ares.mqtt.MqttPublisher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RobotCommandServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void assignsOneUuidSharedByMqttCommandAndRestReceipt() {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService());
        long issuedAt = 1234L;

        assertEquals(RobotCommandService.PublishResult.SENT,
                service.publishOrdered("robot-01", "WALK", issuedAt));

        ArgumentCaptor<Map<String, Object>> command = ArgumentCaptor.forClass(Map.class);
        verify(mqtt).publish(eq("robot-01"), command.capture());
        String commandId = (String) command.getValue().get("commandId");
        assertNotNull(UUID.fromString(commandId));
        assertEquals(commandId, service.commandIdFor("robot-01", issuedAt));
        assertEquals("WALK", command.getValue().get("gait"));
        assertEquals(issuedAt, command.getValue().get("issuedAt"));
    }

    @Test
    void acceptsOnlyReceivedThenOneTerminalResult() {
        RobotCommandService service = publishedService("robot-01", "cmd-1", 100L, "WALK");

        assertTrue(service.acceptCommandResult("robot-01", "cmd-1", 100L, "WALK", "RECEIVED"));
        assertFalse(service.acceptCommandResult("robot-01", "cmd-1", 100L, "WALK", "RECEIVED"));
        assertTrue(service.acceptCommandResult("robot-01", "cmd-1", 100L, "WALK", "APPLIED"));
        assertFalse(service.acceptCommandResult("robot-01", "cmd-1", 100L, "WALK", "APPLIED"));
        assertFalse(service.acceptCommandResult("robot-01", "cmd-1", 100L, "WALK", "FAILED"));
    }

    @Test
    void rejectsReverseUnknownAndMismatchedResults() {
        RobotCommandService service = publishedService("robot-01", "cmd-1", 100L, "WALK");

        assertFalse(service.acceptCommandResult("robot-01", "cmd-1", 100L, "WALK", "APPLIED"));
        assertFalse(service.acceptCommandResult("robot-01", "unknown", 100L, "WALK", "RECEIVED"));
        assertFalse(service.acceptCommandResult("robot-02", "cmd-1", 100L, "WALK", "RECEIVED"));
        assertFalse(service.acceptCommandResult("robot-01", "cmd-1", 101L, "WALK", "RECEIVED"));
        assertFalse(service.acceptCommandResult("robot-01", "cmd-1", 100L, "STOP", "RECEIVED"));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void rejectsExpiredPendingResult() throws Exception {
        RobotCommandService service = publishedService("robot-01", "cmd-1", 100L, "WALK");
        ConcurrentHashMap pending = (ConcurrentHashMap) org.springframework.test.util.ReflectionTestUtils
                .getField(service, "pendingReceipts");
        Object key = pending.keys().nextElement();
        Object current = pending.get(key);
        var constructor = current.getClass().getDeclaredConstructor(
                long.class, String.class, long.class, String.class);
        constructor.setAccessible(true);
        Object expired = constructor.newInstance(
                100L, "WALK", System.currentTimeMillis() - 31_000L, null);
        pending.put(key, expired);

        assertFalse(service.acceptCommandResult(
                "robot-01", "cmd-1", 100L, "WALK", "RECEIVED"));
    }

    @Test
    void boundsUnacknowledgedReceiptsPerRobotWithoutEvictingOtherRobots() {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService());

        for (int index = 1; index <= 65; index++) {
            assertEquals(RobotCommandService.PublishResult.SENT,
                    service.publishOrdered(
                            "robot-01", "WALK", index, "robot-01-" + index));
        }
        assertEquals(RobotCommandService.PublishResult.SENT,
                service.publishOrdered("robot-02", "STOP", 1L, "robot-02-1"));

        int accepted = 0;
        int evicted = 0;
        for (int index = 1; index <= 65; index++) {
            if (service.acceptCommandResult(
                    "robot-01", "robot-01-" + index, index, "WALK", "RECEIVED")) {
                accepted++;
            } else {
                evicted++;
            }
        }
        assertEquals(64, accepted);
        assertEquals(1, evicted);
        assertTrue(service.acceptCommandResult(
                "robot-02", "robot-02-1", 1L, "STOP", "RECEIVED"));
    }

    private RobotCommandService publishedService(
            String robotId, String commandId, long issuedAt, String gait) {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq(robotId), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        RobotCommandService service = new RobotCommandService(mqtt, new RobotControlLeaseService());
        assertEquals(RobotCommandService.PublishResult.SENT,
                service.publishOrdered(robotId, gait, issuedAt, commandId));
        return service;
    }
}
