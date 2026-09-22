package com.ares.service;

import com.ares.mqtt.MqttPublisher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doAnswer;

class RobotCommandServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void assignsOneUuidSharedByMqttCommandAndRestReceipt() {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), mock(RobotSafetyService.class));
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
    void exactHttpRetryIsIdempotentButSameCommandIdConflictIsRejected() {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), mock(RobotSafetyService.class));

        assertEquals(RobotCommandService.PublishResult.SENT,
                service.publishOrdered("robot-01", "WALK", 100L, "cmd-retry"));
        assertEquals("cmd-retry", service.commandIdFor("robot-01", 100L));
        assertEquals(RobotCommandService.PublishResult.SENT,
                service.publishOrdered("robot-01", "WALK", 100L, "cmd-retry"));
        assertEquals(RobotCommandService.PublishResult.STALE,
                service.publishOrdered("robot-01", "TURN_LEFT", 100L, "cmd-retry"));
        assertEquals(RobotCommandService.PublishResult.STALE,
                service.publishOrdered("robot-01", "WALK", 101L, "cmd-retry"));
        assertEquals(RobotCommandService.PublishResult.SENT,
                service.publishOrdered("robot-01", "STOP", 101L, "cmd-next"));
        assertEquals(RobotCommandService.PublishResult.SENT,
                service.publishOrdered("robot-01", "WALK", 100L, "cmd-retry"));

        verify(mqtt, times(2)).publish(eq("robot-01"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void safetyStopCompletesOnlyAfterMatchingApplied() throws Exception {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        RobotSafetyService safety = mock(RobotSafetyService.class);
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), safety);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<RobotCommandService.StopResult> result = executor.submit(
                    () -> service.emergencyStopAndAwaitApplied("robot-01", 1_000L));
            ArgumentCaptor<Map<String, Object>> command = ArgumentCaptor.forClass(Map.class);
            verify(mqtt, timeout(500)).publish(eq("robot-01"), command.capture());
            String commandId = command.getValue().get("commandId").toString();
            long issuedAt = ((Number) command.getValue().get("issuedAt")).longValue();

            assertTrue(service.acceptCommandResult(
                    "robot-01", commandId, issuedAt, "STOP", "RECEIVED"));
            assertFalse(result.isDone());
            assertTrue(service.acceptCommandResult(
                    "robot-01", commandId, issuedAt, "STOP", "APPLIED"));
            assertEquals(RobotCommandService.StopResult.APPLIED,
                    result.get(1, TimeUnit.SECONDS));
            verify(safety).inhibitMovement("robot-01");
            verify(safety).clearMovementInhibit("robot-01");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void concurrentStopsReturnTheirOwnExactCommandIds() throws Exception {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), mock(RobotSafetyService.class));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<RobotCommandService.StopOutcome> first = executor.submit(
                    () -> service.emergencyStopAndAwaitOutcome("robot-01", 2_000L));
            Future<RobotCommandService.StopOutcome> second = executor.submit(
                    () -> service.emergencyStopAndAwaitOutcome("robot-01", 2_000L));
            ArgumentCaptor<Map<String, Object>> commands = ArgumentCaptor.forClass(Map.class);
            verify(mqtt, timeout(1_000).times(2)).publish(eq("robot-01"), commands.capture());

            for (Map<String, Object> command : commands.getAllValues()) {
                String commandId = command.get("commandId").toString();
                long issuedAt = ((Number) command.get("issuedAt")).longValue();
                assertTrue(service.acceptCommandResult(
                        "robot-01", commandId, issuedAt, "STOP", "RECEIVED"));
                assertTrue(service.acceptCommandResult(
                        "robot-01", commandId, issuedAt, "STOP", "APPLIED"));
            }

            RobotCommandService.StopOutcome firstOutcome = first.get(1, TimeUnit.SECONDS);
            RobotCommandService.StopOutcome secondOutcome = second.get(1, TimeUnit.SECONDS);
            assertEquals(RobotCommandService.StopResult.APPLIED, firstOutcome.result());
            assertEquals(RobotCommandService.StopResult.APPLIED, secondOutcome.result());
            assertEquals(new HashSet<>(commands.getAllValues().stream()
                            .map(command -> command.get("commandId").toString()).toList()),
                    new HashSet<>(java.util.List.of(
                            firstOutcome.commandId(), secondOutcome.commandId())));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentAppliedThenFailedLeavesPersistedInterlockSetAndLaterRetryCanClear()
            throws Exception {
        assertMixedStopOutcomesRemainFailClosed(false);
    }

    @Test
    void concurrentFailedThenAppliedLeavesPersistedInterlockSetAndLaterRetryCanClear()
            throws Exception {
        assertMixedStopOutcomesRemainFailClosed(true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void blocksMovementUntilSafetyStopWaitHasFullyEnded() throws Exception {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), mock(RobotSafetyService.class));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<RobotCommandService.StopResult> result = executor.submit(
                    () -> service.emergencyStopAndAwaitApplied("robot-01", 1_000L));
            ArgumentCaptor<Map<String, Object>> command = ArgumentCaptor.forClass(Map.class);
            verify(mqtt, timeout(500)).publish(eq("robot-01"), command.capture());
            Map<String, Object> stop = command.getValue();

            assertEquals(RobotCommandService.PublishResult.SAFETY_STOP_PENDING,
                    service.publishOrdered("robot-01", "WALK",
                            ((Number) stop.get("issuedAt")).longValue() + 1, "blocked-walk"));
            assertTrue(service.acceptCommandResult(
                    "robot-01", stop.get("commandId").toString(),
                    ((Number) stop.get("issuedAt")).longValue(), "STOP", "RECEIVED"));
            assertTrue(service.acceptCommandResult(
                    "robot-01", stop.get("commandId").toString(),
                    ((Number) stop.get("issuedAt")).longValue(), "STOP", "APPLIED"));
            assertEquals(RobotCommandService.StopResult.APPLIED,
                    result.get(1, TimeUnit.SECONDS));
            assertEquals(RobotCommandService.PublishResult.SENT,
                    service.publishOrdered("robot-01", "WALK",
                            ((Number) stop.get("issuedAt")).longValue() + 2, "allowed-walk"));
            verify(mqtt, times(2)).publish(eq("robot-01"), org.mockito.ArgumentMatchers.any());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsMovementBlockedAfterAppliedUntilAssignmentTransactionCommits() throws Exception {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        AtomicReference<Map<String, Object>> published = new AtomicReference<>();
        CountDownLatch stopPublished = new CountDownLatch(1);
        when(mqtt.publish(eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            Map<String, Object> command = call.getArgument(1);
            if ("STOP".equals(command.get("gait"))) {
                published.set(command);
                stopPublished.countDown();
            }
            return true;
        });
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), mock(RobotSafetyService.class));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        TransactionSynchronizationManager.initSynchronization();
        try {
            Future<?> ack = executor.submit(() -> {
                try {
                    assertTrue(stopPublished.await(1, TimeUnit.SECONDS));
                    Map<String, Object> stop = published.get();
                    String commandId = stop.get("commandId").toString();
                    long issuedAt = ((Number) stop.get("issuedAt")).longValue();
                    assertTrue(service.acceptCommandResult(
                            "robot-01", commandId, issuedAt, "STOP", "RECEIVED"));
                    assertTrue(service.acceptCommandResult(
                            "robot-01", commandId, issuedAt, "STOP", "APPLIED"));
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(exception);
                }
            });
            assertEquals(RobotCommandService.StopResult.APPLIED,
                    service.emergencyStopAndAwaitApplied("robot-01", 1_000L));
            ack.get(1, TimeUnit.SECONDS);
            long afterStop = ((Number) published.get().get("issuedAt")).longValue() + 1;
            assertEquals(RobotCommandService.PublishResult.SAFETY_STOP_PENDING,
                    service.publishOrdered("robot-01", "WALK", afterStop, "before-commit"));

            TransactionSynchronizationManager.getSynchronizations().forEach(
                    synchronization -> synchronization.afterCompletion(
                            TransactionSynchronization.STATUS_COMMITTED));
            assertEquals(RobotCommandService.PublishResult.SENT,
                    service.publishOrdered("robot-01", "WALK", afterStop + 1, "after-commit"));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            executor.shutdownNow();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void safetyStopFailedAndTimeoutAreTerminalAndRejectLateApplied() throws Exception {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), mock(RobotSafetyService.class));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<RobotCommandService.StopResult> failed = executor.submit(
                    () -> service.emergencyStopAndAwaitApplied("robot-01", 1_000L));
            ArgumentCaptor<Map<String, Object>> commands = ArgumentCaptor.forClass(Map.class);
            verify(mqtt, timeout(500)).publish(eq("robot-01"), commands.capture());
            String failedId = commands.getValue().get("commandId").toString();
            long failedAt = ((Number) commands.getValue().get("issuedAt")).longValue();
            assertTrue(service.acceptCommandResult(
                    "robot-01", failedId, failedAt, "STOP", "FAILED"));
            assertEquals(RobotCommandService.StopResult.FAILED,
                    failed.get(1, TimeUnit.SECONDS));

            RobotCommandService.StopResult timedOut =
                    service.emergencyStopAndAwaitApplied("robot-01", 1L);
            assertEquals(RobotCommandService.StopResult.TIMEOUT, timedOut);
            assertEquals(RobotCommandService.PublishResult.SAFETY_STOP_PENDING,
                    service.publishOrdered("robot-01", "WALK",
                            System.currentTimeMillis() + 1, "blocked-after-timeout"));
            verify(mqtt, times(2)).publish(eq("robot-01"), commands.capture());
            Map<String, Object> timeoutCommand = commands.getAllValues().get(1);
            assertFalse(service.acceptCommandResult(
                    "robot-01", timeoutCommand.get("commandId").toString(),
                    ((Number) timeoutCommand.get("issuedAt")).longValue(), "STOP", "RECEIVED"));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void recoversMemoryInterlockWhenPersistingInhibitFailsThenRetryIsApplied() throws Exception {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        RobotSafetyService safety = mock(RobotSafetyService.class);
        doThrow(new IllegalStateException("db unavailable"))
                .doNothing().when(safety).inhibitMovement("robot-01");
        doNothing().when(safety).clearMovementInhibit("robot-01");
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), safety);

        assertThrows(IllegalStateException.class,
                () -> service.emergencyStopAndAwaitApplied("robot-01", 1_000L));
        assertEquals(RobotCommandService.PublishResult.SAFETY_STOP_PENDING,
                service.publishOrdered("robot-01", "WALK", 1L, "blocked-after-db-failure"));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<RobotCommandService.StopResult> retry = executor.submit(
                    () -> service.emergencyStopAndAwaitApplied("robot-01", 1_000L));
            ArgumentCaptor<Map<String, Object>> command = ArgumentCaptor.forClass(Map.class);
            verify(mqtt, timeout(500)).publish(eq("robot-01"), command.capture());
            Map<String, Object> stop = command.getValue();
            String commandId = stop.get("commandId").toString();
            long issuedAt = ((Number) stop.get("issuedAt")).longValue();
            assertTrue(service.acceptCommandResult(
                    "robot-01", commandId, issuedAt, "STOP", "RECEIVED"));
            assertTrue(service.acceptCommandResult(
                    "robot-01", commandId, issuedAt, "STOP", "APPLIED"));
            assertEquals(RobotCommandService.StopResult.APPLIED,
                    retry.get(1, TimeUnit.SECONDS));
            assertEquals(RobotCommandService.PublishResult.SENT,
                    service.publishOrdered("robot-01", "WALK", issuedAt + 1, "after-recovery"));
        } finally {
            executor.shutdownNow();
        }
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
        assertTrue(service.acceptCommandResult("robot-01", "cmd-1", 100L, "WALK", "RECEIVED"));
        assertFalse(service.acceptCommandResult("robot-01", "cmd-1", 101L, "WALK", "APPLIED"));
        assertFalse(service.acceptCommandResult("robot-01", "cmd-1", 100L, "STOP", "FAILED"));
        assertTrue(service.acceptCommandResult("robot-01", "cmd-1", 100L, "WALK", "APPLIED"));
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
                mqtt, new RobotControlLeaseService(), mock(RobotSafetyService.class));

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
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), mock(RobotSafetyService.class));
        assertEquals(RobotCommandService.PublishResult.SENT,
                service.publishOrdered(robotId, gait, issuedAt, commandId));
        return service;
    }

    @SuppressWarnings("unchecked")
    private void assertMixedStopOutcomesRemainFailClosed(boolean failureFirst) throws Exception {
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-01"), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        AtomicBoolean persistedInterlock = new AtomicBoolean();
        RobotSafetyService safety = mock(RobotSafetyService.class);
        doAnswer(call -> {
            persistedInterlock.set(true);
            return null;
        }).when(safety).inhibitMovement("robot-01");
        doAnswer(call -> {
            persistedInterlock.set(false);
            return null;
        }).when(safety).clearMovementInhibit("robot-01");
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), safety);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<RobotCommandService.StopOutcome> first = executor.submit(
                    () -> service.emergencyStopAndAwaitOutcome("robot-01", 2_000L));
            Future<RobotCommandService.StopOutcome> second = executor.submit(
                    () -> service.emergencyStopAndAwaitOutcome("robot-01", 2_000L));
            ArgumentCaptor<Map<String, Object>> initial = ArgumentCaptor.forClass(Map.class);
            verify(mqtt, timeout(1_000).times(2)).publish(eq("robot-01"), initial.capture());
            Map<String, Object> applied = initial.getAllValues().get(0);
            Map<String, Object> failed = initial.getAllValues().get(1);

            if (failureFirst) {
                assertTrue(service.acceptCommandResult("robot-01",
                        failed.get("commandId").toString(),
                        ((Number) failed.get("issuedAt")).longValue(), "STOP", "FAILED"));
                verify(safety, timeout(1_000).times(3)).inhibitMovement("robot-01");
                assertTrue(service.acceptCommandResult("robot-01",
                        applied.get("commandId").toString(),
                        ((Number) applied.get("issuedAt")).longValue(), "STOP", "RECEIVED"));
                assertTrue(service.acceptCommandResult("robot-01",
                        applied.get("commandId").toString(),
                        ((Number) applied.get("issuedAt")).longValue(), "STOP", "APPLIED"));
            } else {
                assertTrue(service.acceptCommandResult("robot-01",
                        applied.get("commandId").toString(),
                        ((Number) applied.get("issuedAt")).longValue(), "STOP", "RECEIVED"));
                assertTrue(service.acceptCommandResult("robot-01",
                        applied.get("commandId").toString(),
                        ((Number) applied.get("issuedAt")).longValue(), "STOP", "APPLIED"));
                verify(safety, timeout(1_000)).clearMovementInhibit("robot-01");
                assertTrue(service.acceptCommandResult("robot-01",
                        failed.get("commandId").toString(),
                        ((Number) failed.get("issuedAt")).longValue(), "STOP", "FAILED"));
            }

            assertEquals(java.util.Set.of(
                            RobotCommandService.StopResult.APPLIED,
                            RobotCommandService.StopResult.FAILED),
                    java.util.Set.of(first.get(1, TimeUnit.SECONDS).result(),
                            second.get(1, TimeUnit.SECONDS).result()));
            assertTrue(persistedInterlock.get(),
                    "mixed STOP outcomes must remain fail-closed across process restart");

            Future<RobotCommandService.StopOutcome> retry = executor.submit(
                    () -> service.emergencyStopAndAwaitOutcome("robot-01", 2_000L));
            ArgumentCaptor<Map<String, Object>> allCommands = ArgumentCaptor.forClass(Map.class);
            verify(mqtt, timeout(1_000).times(3)).publish(eq("robot-01"), allCommands.capture());
            Map<String, Object> retryCommand = allCommands.getAllValues().get(2);
            assertTrue(service.acceptCommandResult("robot-01",
                    retryCommand.get("commandId").toString(),
                    ((Number) retryCommand.get("issuedAt")).longValue(), "STOP", "RECEIVED"));
            assertTrue(service.acceptCommandResult("robot-01",
                    retryCommand.get("commandId").toString(),
                    ((Number) retryCommand.get("issuedAt")).longValue(), "STOP", "APPLIED"));
            assertEquals(RobotCommandService.StopResult.APPLIED,
                    retry.get(1, TimeUnit.SECONDS).result());
            assertFalse(persistedInterlock.get(),
                    "a later successful retry may clear failures that happened before it began");
        } finally {
            executor.shutdownNow();
        }
    }
}
