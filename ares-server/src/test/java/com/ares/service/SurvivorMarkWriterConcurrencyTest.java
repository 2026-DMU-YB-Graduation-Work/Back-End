package com.ares.service;

import com.ares.domain.dto.AlertDto;
import com.ares.domain.entity.SurvivorMark;
import com.ares.repository.SurvivorMarkRepository;
import com.ares.repository.ZoneRepository;
import com.ares.websocket.WebSocketPublisher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.annotation.DirtiesContext;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@DataJpaTest
@Import(SurvivorMarkWriter.class)
@DirtiesContext
class SurvivorMarkWriterConcurrencyTest {

    @Autowired
    private SurvivorMarkWriter writer;

    @Autowired
    private SurvivorMarkRepository repository;

    @Test
    void concurrentEventIdInsertCommitsOneWinnerAndRollsBackOneLoser() throws Exception {
        String eventId = "evt-h2-concurrent";
        LocalDateTime detectedAt = LocalDateTime.now();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> attempts = List.of(
                    executor.submit(() -> insertAfterBarrier(eventId, detectedAt, ready, start)),
                    executor.submit(() -> insertAfterBarrier(eventId, detectedAt, ready, start)));
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            start.countDown();

            int successes = 0;
            for (Future<Boolean> attempt : attempts) {
                if (attempt.get(5, TimeUnit.SECONDS)) successes++;
            }

            assertEquals(1, successes);
            assertTrue(repository.findByEventId(eventId).isPresent());
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentExactRetryStoresOnceAndAllowsAtLeastOnceRealtimeDelivery() throws Exception {
        String eventId = "evt-service-concurrent";
        long detectedAt = System.currentTimeMillis();
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = new SurvivorService(
                repository, mock(ZoneRepository.class), webSocket, writer, new SensorRealtimeStore(), defaultPriorityCalculator());
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> attempts = List.of(
                    executor.submit(() -> markAfterBarrier(
                            service, alert(eventId, detectedAt), ready, start)),
                    executor.submit(() -> markAfterBarrier(
                            service, alert(eventId, detectedAt), ready, start)));
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            start.countDown();
            for (Future<?> attempt : attempts) attempt.get(5, TimeUnit.SECONDS);

            SurvivorMark stored = repository.findByEventId(eventId).orElseThrow();
            assertEquals("robot-01", stored.getRobotId());
            assertEquals(0.9, stored.getDetectionConfidence());
            verify(webSocket, times(2)).broadcastAlert(org.mockito.ArgumentMatchers.any());
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentEventIdCollisionRejectsDifferentDetectionPayload() throws Exception {
        String eventId = "evt-service-collision";
        long detectedAt = System.currentTimeMillis();
        WebSocketPublisher webSocket = mock(WebSocketPublisher.class);
        SurvivorService service = new SurvivorService(
                repository, mock(ZoneRepository.class), webSocket, writer, new SensorRealtimeStore(), defaultPriorityCalculator());
        AlertDto first = alert(eventId, detectedAt);
        AlertDto conflicting = alert(eventId, detectedAt);
        conflicting.setDetectionConfidence(0.7);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<RuntimeException>> attempts = List.of(
                    executor.submit(() -> markOutcomeAfterBarrier(service, first, ready, start)),
                    executor.submit(() -> markOutcomeAfterBarrier(service, conflicting, ready, start)));
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            start.countDown();

            int successes = 0;
            int collisions = 0;
            for (Future<RuntimeException> attempt : attempts) {
                RuntimeException outcome = attempt.get(5, TimeUnit.SECONDS);
                if (outcome == null) successes++;
                else if (outcome instanceof IllegalArgumentException) collisions++;
            }

            assertEquals(1, successes);
            assertEquals(1, collisions);
            verify(webSocket, times(1)).broadcastAlert(org.mockito.ArgumentMatchers.any());
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private boolean insertAfterBarrier(String eventId, LocalDateTime detectedAt,
                                       CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(2, TimeUnit.SECONDS)) throw new IllegalStateException("start timeout");
        try {
            writer.insert(SurvivorMark.builder()
                    .eventId(eventId)
                    .robotId("robot-01")
                    .detectedAt(detectedAt)
                    .objectType("person")
                    .detectionConfidence(0.9)
                    .build());
            return true;
        } catch (DataIntegrityViolationException expected) {
            return false;
        }
    }

    private void markAfterBarrier(SurvivorService service, AlertDto alert,
                                  CountDownLatch ready, CountDownLatch start) {
        ready.countDown();
        try {
            if (!start.await(2, TimeUnit.SECONDS)) throw new IllegalStateException("start timeout");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
        service.mark(alert);
    }

    private RuntimeException markOutcomeAfterBarrier(SurvivorService service, AlertDto alert,
                                                      CountDownLatch ready, CountDownLatch start) {
        try {
            markAfterBarrier(service, alert, ready, start);
            return null;
        } catch (RuntimeException exception) {
            return exception;
        }
    }

    private AlertDto alert(String eventId, long detectedAt) {
        AlertDto alert = new AlertDto();
        alert.setRobotId("robot-01");
        alert.setEventId(eventId);
        alert.setTimestamp(detectedAt);
        alert.setDetectedAt(java.time.Instant.ofEpochMilli(detectedAt).toString());
        alert.setObjectType("person");
        alert.setDetectionConfidence(0.9);
        return alert;
    }
    private EnvironmentPriorityCalculator defaultPriorityCalculator() {
        return new EnvironmentPriorityCalculator(25, 50, 0.2, 0, 1023, "adc");
    }

}
