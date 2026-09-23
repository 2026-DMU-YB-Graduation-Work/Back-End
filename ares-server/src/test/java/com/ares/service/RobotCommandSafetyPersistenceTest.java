package com.ares.service;

import com.ares.domain.entity.Robot;
import com.ares.mqtt.MqttPublisher;
import com.ares.repository.RobotRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DataJpaTest
@Import(RobotSafetyService.class)
@DirtiesContext
class RobotCommandSafetyPersistenceTest {

    @Autowired
    private RobotRepository robotRepository;

    @Autowired
    private RobotSafetyService robotSafetyService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void failedConcurrentStopRemainsPersistedWhenAppliedWaiterCompletesLast() throws Exception {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        requiresNew.executeWithoutResult(ignored -> robotRepository.saveAndFlush(Robot.builder()
                .robotKey("robot-persist")
                .videoUrl("http://127.0.0.1:5001/video_feed")
                .status(Robot.RobotStatus.ONLINE)
                .usageStatus(Robot.UsageStatus.IN_USE)
                .hardwareReady(true)
                .createdAt(LocalDateTime.now())
                .build()));

        ThreadLocal<String> caller = new ThreadLocal<>();
        Map<String, Map<String, Object>> commands = new ConcurrentHashMap<>();
        CountDownLatch published = new CountDownLatch(2);
        MqttPublisher mqtt = mock(MqttPublisher.class);
        when(mqtt.publish(eq("robot-persist"), any())).thenAnswer(invocation -> {
            commands.put(caller.get(), invocation.getArgument(1));
            published.countDown();
            return true;
        });
        RobotCommandService service = new RobotCommandService(
                mqtt, new RobotControlLeaseService(), robotSafetyService);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<RobotCommandService.StopOutcome> applied = executor.submit(() -> {
                caller.set("applied");
                return service.emergencyStopAndAwaitOutcome("robot-persist", 2_000L);
            });
            Future<RobotCommandService.StopOutcome> failed = executor.submit(() -> {
                caller.set("failed");
                return service.emergencyStopAndAwaitOutcome("robot-persist", 2_000L);
            });
            assertTrue(published.await(2, TimeUnit.SECONDS));

            Map<String, Object> failedCommand = commands.get("failed");
            assertTrue(service.acceptCommandResult("robot-persist",
                    failedCommand.get("commandId").toString(),
                    ((Number) failedCommand.get("issuedAt")).longValue(), "STOP", "FAILED"));
            assertEquals(RobotCommandService.StopResult.FAILED,
                    failed.get(2, TimeUnit.SECONDS).result());

            Map<String, Object> appliedCommand = commands.get("applied");
            assertTrue(service.acceptCommandResult("robot-persist",
                    appliedCommand.get("commandId").toString(),
                    ((Number) appliedCommand.get("issuedAt")).longValue(), "STOP", "RECEIVED"));
            assertTrue(service.acceptCommandResult("robot-persist",
                    appliedCommand.get("commandId").toString(),
                    ((Number) appliedCommand.get("issuedAt")).longValue(), "STOP", "APPLIED"));
            assertEquals(RobotCommandService.StopResult.APPLIED,
                    applied.get(2, TimeUnit.SECONDS).result());

            Boolean persistedAfterWaiters = requiresNew.execute(ignored -> robotRepository
                    .findByRobotKey("robot-persist").orElseThrow().isMovementInhibited());
            assertEquals(true, persistedAfterWaiters,
                    "a restarted server must read the mixed STOP outcome as fail-closed");
        } finally {
            executor.shutdownNow();
        }
    }
}
