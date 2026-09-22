package com.ares.service;

import com.ares.mqtt.MqttPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RobotCommandService {

    public enum PublishResult { SENT, STALE, SAFETY_STOP_PENDING, BROKER_UNAVAILABLE }
    public enum StopResult { APPLIED, FAILED, TIMEOUT, BROKER_UNAVAILABLE }
    public record StopOutcome(StopResult result, String commandId) {}

    private final MqttPublisher mqttPublisher;
    private final RobotControlLeaseService controlLeaseService;
    private final RobotSafetyService robotSafetyService;
    private final ConcurrentHashMap<String, Long> latestIssuedAt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> commandLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CommandReceipt> latestReceipt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ReceiptKey, CommandReceipt> publishedReceipts =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ReceiptKey, PendingReceipt> pendingReceipts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ReceiptKey, CompletableFuture<StopResult>> terminalSignals =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ReceiptKey, TerminalReceipt> terminalReceipts =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> safetyStopTransitions =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> safetyFailureGenerations =
            new ConcurrentHashMap<>();
    private final Set<String> safetyStopFaults = ConcurrentHashMap.newKeySet();

    private static final long RECEIPT_TTL_MILLIS = 30_000L;
    // 500 ms heartbeat over the 30 second TTL produces at most 60 outstanding receipts.
    // A small allowance absorbs scheduler/network jitter without allowing unbounded growth.
    private static final int MAX_PENDING_RECEIPTS_PER_ROBOT = 64;
    private static final Set<String> RESULT_STATES = Set.of("RECEIVED", "APPLIED", "FAILED");

    @Value("${mock.enabled:false}")
    private boolean mockEnabled;

    public PublishResult publishOrdered(String robotId, String gait, long issuedAt) {
        return publishOrdered(robotId, gait, issuedAt, null);
    }

    public PublishResult publishOrdered(
            String robotId, String gait, long issuedAt, String requestedCommandId) {
        synchronized (commandLocks.computeIfAbsent(robotId, ignored -> new Object())) {
            if (!"STOP".equals(gait) && isSafetyStopPending(robotId)) {
                return PublishResult.SAFETY_STOP_PENDING;
            }
            long now = System.currentTimeMillis();
            purgeExpired(now);
            ReceiptKey requestedKey = requestedCommandId == null
                    ? null : new ReceiptKey(robotId, requestedCommandId);
            CommandReceipt existing = requestedKey == null
                    ? null : publishedReceipts.get(requestedKey);
            if (existing != null) {
                return existing.issuedAt() == issuedAt && existing.gait().equals(gait)
                        ? PublishResult.SENT : PublishResult.STALE;
            }
            long previous = latestIssuedAt.getOrDefault(robotId, 0L);
            if (issuedAt <= previous) return PublishResult.STALE;
            String commandId = requestedCommandId == null
                    ? UUID.randomUUID().toString() : requestedCommandId;

            Map<String, Object> command = Map.of(
                    "commandId", commandId,
                    "gait", gait,
                    "requestedAt", Instant.now().toString(),
                    "issuedAt", issuedAt
            );
            ReceiptKey receiptKey = new ReceiptKey(robotId, commandId);
            preparePendingSlot(robotId, now);
            PendingReceipt pending = new PendingReceipt(issuedAt, gait, now, null);
            pendingReceipts.put(receiptKey, pending);
            if (!mqttPublisher.publish(robotId, command)) {
                pendingReceipts.remove(receiptKey, pending);
                return PublishResult.BROKER_UNAVAILABLE;
            }
            latestIssuedAt.put(robotId, issuedAt);
            CommandReceipt receipt = new CommandReceipt(issuedAt, commandId, gait, now);
            latestReceipt.put(robotId, receipt);
            publishedReceipts.put(receiptKey, receipt);
            return PublishResult.SENT;
        }
    }

    /**
     * Safety-sensitive assignment changes must wait for the exact STOP command to be ACKed as
     * APPLIED by Raspberry Pi. Broker acceptance alone is never treated as physical stop proof.
     */
    public StopResult emergencyStopAndAwaitApplied(String robotId, long timeoutMillis) {
        return emergencyStopAndAwaitOutcome(robotId, timeoutMillis).result();
    }

    /**
     * Returns the terminal result together with the exact STOP receipt that produced it.
     * The command id must not be recovered from latestReceipt because another concurrent STOP
     * may become latest while this caller is resuming from its terminal signal.
     */
    public StopOutcome emergencyStopAndAwaitOutcome(String robotId, long timeoutMillis) {
        if (robotId == null || robotId.isBlank() || mockEnabled) {
            if (robotId != null) controlLeaseService.forceRelease(robotId);
            return new StopOutcome(StopResult.APPLIED, null);
        }
        long failureGenerationAtStart = safetyFailureGeneration(robotId);
        beginSafetyStopTransition(robotId);
        boolean releaseAfterCall = true;
        try {
            robotSafetyService.inhibitMovement(robotId);
            releaseAfterCall = registerSafetyStopReleaseAfterTransaction(robotId);
            EmergencyCommand stop = publishEmergencyStop(robotId, true);
            if (stop == null) return new StopOutcome(recordSafetyStopOutcome(
                    robotId, StopResult.BROKER_UNAVAILABLE, failureGenerationAtStart), null);
            try {
                StopResult result = stop.signal().get(
                        Math.max(1L, timeoutMillis), TimeUnit.MILLISECONDS);
                return new StopOutcome(recordSafetyStopOutcome(
                                robotId, result, failureGenerationAtStart),
                        stop.key().commandId());
            } catch (TimeoutException exception) {
                markTimedOut(stop.key(), stop.pending());
                return new StopOutcome(recordSafetyStopOutcome(
                                robotId, StopResult.TIMEOUT, failureGenerationAtStart),
                        stop.key().commandId());
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                markTimedOut(stop.key(), stop.pending());
                return new StopOutcome(recordSafetyStopOutcome(
                                robotId, StopResult.TIMEOUT, failureGenerationAtStart),
                        stop.key().commandId());
            } catch (ExecutionException exception) {
                markTerminal(stop.key(), StopResult.FAILED);
                return new StopOutcome(recordSafetyStopOutcome(
                                robotId, StopResult.FAILED, failureGenerationAtStart),
                        stop.key().commandId());
            } finally {
                terminalSignals.remove(stop.key(), stop.signal());
            }
        } catch (RuntimeException exception) {
            recordExceptionalSafetyStopFailure(
                    robotId, failureGenerationAtStart, exception);
            throw exception;
        } finally {
            if (releaseAfterCall) endSafetyStopTransition(robotId);
        }
    }

    private void beginSafetyStopTransition(String robotId) {
        safetyStopTransitions.compute(robotId, (ignored, count) -> {
            if (count == null) return new AtomicInteger(1);
            count.incrementAndGet();
            return count;
        });
    }

    private boolean registerSafetyStopReleaseAfterTransaction(String robotId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return true;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                endSafetyStopTransition(robotId);
            }
        });
        return false;
    }

    private void endSafetyStopTransition(String robotId) {
        safetyStopTransitions.computeIfPresent(robotId,
                (ignored, count) -> count.decrementAndGet() <= 0 ? null : count);
    }

    private boolean isSafetyStopPending(String robotId) {
        AtomicInteger count = safetyStopTransitions.get(robotId);
        return (count != null && count.get() > 0) || safetyStopFaults.contains(robotId);
    }

    private long safetyFailureGeneration(String robotId) {
        return safetyFailureGenerations
                .computeIfAbsent(robotId, ignored -> new AtomicLong())
                .get();
    }

    private StopResult recordSafetyStopOutcome(
            String robotId, StopResult result, long failureGenerationAtStart) {
        synchronized (commandLocks.computeIfAbsent(robotId, ignored -> new Object())) {
            AtomicLong generation = safetyFailureGenerations
                    .computeIfAbsent(robotId, ignored -> new AtomicLong());
            if (result == StopResult.APPLIED) {
                if (generation.get() == failureGenerationAtStart) {
                    robotSafetyService.clearMovementInhibit(robotId);
                    safetyStopFaults.remove(robotId);
                } else {
                    // A concurrent STOP failed after this call began. Its persisted interlock
                    // must win regardless of which HTTP waiter resumes last.
                    safetyStopFaults.add(robotId);
                }
            } else {
                generation.incrementAndGet();
                safetyStopFaults.add(robotId);
                robotSafetyService.inhibitMovement(robotId);
            }
        }
        return result;
    }

    private void recordExceptionalSafetyStopFailure(
            String robotId, long failureGenerationAtStart, RuntimeException original) {
        synchronized (commandLocks.computeIfAbsent(robotId, ignored -> new Object())) {
            AtomicLong generation = safetyFailureGenerations
                    .computeIfAbsent(robotId, ignored -> new AtomicLong());
            safetyStopFaults.add(robotId);
            // If the terminal outcome already advanced this call's generation before its DB
            // write failed, do not count or repeat the same failure. Otherwise persist the
            // fail-closed state independently before propagating the original exception.
            if (generation.get() != failureGenerationAtStart) return;
            generation.incrementAndGet();
            try {
                robotSafetyService.inhibitMovement(robotId);
            } catch (RuntimeException persistenceFailure) {
                original.addSuppressed(persistenceFailure);
            }
        }
    }

    private EmergencyCommand publishEmergencyStop(String robotId, boolean awaitTerminal) {
        synchronized (commandLocks.computeIfAbsent(robotId, ignored -> new Object())) {
            long issuedAt = Math.max(
                    System.currentTimeMillis(), latestIssuedAt.getOrDefault(robotId, 0L) + 1);
            String commandId = UUID.randomUUID().toString();
            Map<String, Object> command = Map.of(
                    "commandId", commandId,
                    "gait", "STOP",
                    "emergency", true,
                    "requestedAt", Instant.now().toString(),
                    "issuedAt", issuedAt
            );
            ReceiptKey receiptKey = new ReceiptKey(robotId, commandId);
            long now = System.currentTimeMillis();
            preparePendingSlot(robotId, now);
            PendingReceipt pending = new PendingReceipt(
                    issuedAt, "STOP", now, null);
            pendingReceipts.put(receiptKey, pending);
            CompletableFuture<StopResult> signal = awaitTerminal
                    ? new CompletableFuture<>() : null;
            if (signal != null) terminalSignals.put(receiptKey, signal);
            if (!mqttPublisher.publish(robotId, command)) {
                pendingReceipts.remove(receiptKey, pending);
                if (signal != null) terminalSignals.remove(receiptKey, signal);
                return null;
            }
            latestIssuedAt.put(robotId, issuedAt);
            CommandReceipt receipt = new CommandReceipt(
                    issuedAt, command.get("commandId").toString(), "STOP", now);
            latestReceipt.put(robotId, receipt);
            publishedReceipts.put(receiptKey, receipt);
            controlLeaseService.forceRelease(robotId);
            return new EmergencyCommand(receiptKey, pending, signal);
        }
    }

    public String commandIdFor(String robotId, long issuedAt) {
        CommandReceipt receipt = latestReceipt.get(robotId);
        if (receipt != null && receipt.issuedAt() == issuedAt) return receipt.commandId();
        return publishedReceipts.entrySet().stream()
                .filter(entry -> entry.getKey().robotId().equals(robotId)
                        && entry.getValue().issuedAt() == issuedAt)
                .map(entry -> entry.getValue().commandId())
                .findFirst()
                .orElse(null);
    }

    public String latestCommandId(String robotId) {
        CommandReceipt receipt = latestReceipt.get(robotId);
        return receipt == null ? null : receipt.commandId();
    }

    /**
     * Accept a robot acknowledgement only when it belongs to a recently published command and
     * follows SENT -> RECEIVED -> (APPLIED|FAILED). Terminal and duplicate messages are rejected.
     */
    public boolean acceptCommandResult(
            String robotId, String commandId, long issuedAt, String gait, String status) {
        if (robotId == null || commandId == null || gait == null || !RESULT_STATES.contains(status)) {
            return false;
        }
        long now = System.currentTimeMillis();
        purgeExpired(now);
        ReceiptKey key = new ReceiptKey(robotId, commandId);
        final boolean[] accepted = {false};
        final StopResult[] terminal = {null};
        pendingReceipts.computeIfPresent(key, (ignored, pending) -> {
            if (now - pending.createdAt() > RECEIPT_TTL_MILLIS) {
                return null;
            }
            // A malformed acknowledgement must not discard the genuine pending
            // command: its matching RECEIVED/APPLIED may still arrive afterwards.
            if (pending.issuedAt() != issuedAt || !pending.gait().equals(gait)) {
                return pending;
            }
            String previous = pending.state();
            boolean transitionAllowed = previous == null
                    ? ("RECEIVED".equals(status) || "FAILED".equals(status))
                    : "RECEIVED".equals(previous)
                    && ("APPLIED".equals(status) || "FAILED".equals(status));
            if (!transitionAllowed) return pending;
            accepted[0] = true;
            if ("APPLIED".equals(status) || "FAILED".equals(status)) {
                terminal[0] = "APPLIED".equals(status)
                        ? StopResult.APPLIED : StopResult.FAILED;
                return null;
            }
            return new PendingReceipt(pending.issuedAt(), pending.gait(), pending.createdAt(), status);
        });
        if (terminal[0] != null) markTerminal(key, terminal[0]);
        return accepted[0];
    }

    private void purgeExpired(long now) {
        pendingReceipts.forEach((key, pending) -> {
            if (now - pending.createdAt() > RECEIPT_TTL_MILLIS) {
                markTimedOut(key, pending);
            }
        });
        publishedReceipts.entrySet().removeIf(
                entry -> now - entry.getValue().createdAt() > RECEIPT_TTL_MILLIS);
        terminalReceipts.entrySet().removeIf(
                entry -> now - entry.getValue().completedAt() > RECEIPT_TTL_MILLIS);
    }

    private void preparePendingSlot(String robotId, long now) {
        purgeExpired(now);
        long overflow = pendingReceipts.keySet().stream()
                .filter(key -> key.robotId().equals(robotId))
                .count() - MAX_PENDING_RECEIPTS_PER_ROBOT + 1;
        if (overflow <= 0) return;
        pendingReceipts.entrySet().stream()
                .filter(entry -> entry.getKey().robotId().equals(robotId))
                .sorted(java.util.Comparator.comparingLong(entry -> entry.getValue().createdAt()))
                .limit(overflow)
                .forEach(entry -> markTimedOut(entry.getKey(), entry.getValue()));
    }

    private void markTimedOut(ReceiptKey key, PendingReceipt pending) {
        if (pendingReceipts.remove(key, pending)) markTerminal(key, StopResult.TIMEOUT);
    }

    private void markTerminal(ReceiptKey key, StopResult result) {
        terminalReceipts.put(key, new TerminalReceipt(result, System.currentTimeMillis()));
        CompletableFuture<StopResult> signal = terminalSignals.get(key);
        if (signal != null) signal.complete(result);
    }

    private record CommandReceipt(long issuedAt, String commandId, String gait, long createdAt) {}
    private record ReceiptKey(String robotId, String commandId) {}
    private record PendingReceipt(long issuedAt, String gait, long createdAt, String state) {}
    private record TerminalReceipt(StopResult result, long completedAt) {}
    private record EmergencyCommand(
            ReceiptKey key, PendingReceipt pending, CompletableFuture<StopResult> signal) {}
}
