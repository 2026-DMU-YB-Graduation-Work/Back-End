package com.ares.service;

import com.ares.mqtt.MqttPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RobotCommandService {

    public enum PublishResult { SENT, STALE, BROKER_UNAVAILABLE }

    private final MqttPublisher mqttPublisher;
    private final RobotControlLeaseService controlLeaseService;
    private final ConcurrentHashMap<String, Long> latestIssuedAt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> commandLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CommandReceipt> latestReceipt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ReceiptKey, PendingReceipt> pendingReceipts = new ConcurrentHashMap<>();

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
            long now = System.currentTimeMillis();
            preparePendingSlot(robotId, now);
            PendingReceipt pending = new PendingReceipt(issuedAt, gait, now, null);
            pendingReceipts.put(receiptKey, pending);
            if (!mqttPublisher.publish(robotId, command)) {
                pendingReceipts.remove(receiptKey, pending);
                return PublishResult.BROKER_UNAVAILABLE;
            }
            latestIssuedAt.put(robotId, issuedAt);
            latestReceipt.put(robotId, new CommandReceipt(issuedAt, commandId));
            return PublishResult.SENT;
        }
    }

    /** 배정 정보를 변경하기 전에 로봇 정지를 MQTT에 먼저 전달한다. */
    public boolean emergencyStop(String robotId) {
        if (robotId == null || robotId.isBlank()) return true;
        if (mockEnabled) {
            controlLeaseService.forceRelease(robotId);
            return true;
        }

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
            if (!mqttPublisher.publish(robotId, command)) {
                pendingReceipts.remove(receiptKey, pending);
                return false;
            }
            latestIssuedAt.put(robotId, issuedAt);
            latestReceipt.put(robotId, new CommandReceipt(
                    issuedAt, command.get("commandId").toString()));
            controlLeaseService.forceRelease(robotId);
            return true;
        }
    }

    public String commandIdFor(String robotId, long issuedAt) {
        CommandReceipt receipt = latestReceipt.get(robotId);
        return receipt != null && receipt.issuedAt() == issuedAt ? receipt.commandId() : null;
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
        pendingReceipts.computeIfPresent(key, (ignored, pending) -> {
            if (now - pending.createdAt() > RECEIPT_TTL_MILLIS
                    || pending.issuedAt() != issuedAt
                    || !pending.gait().equals(gait)) {
                return null;
            }
            String previous = pending.state();
            boolean transitionAllowed = previous == null
                    ? ("RECEIVED".equals(status) || "FAILED".equals(status))
                    : "RECEIVED".equals(previous)
                    && ("APPLIED".equals(status) || "FAILED".equals(status));
            if (!transitionAllowed) return pending;
            accepted[0] = true;
            if ("APPLIED".equals(status) || "FAILED".equals(status)) return null;
            return new PendingReceipt(pending.issuedAt(), pending.gait(), pending.createdAt(), status);
        });
        return accepted[0];
    }

    private void purgeExpired(long now) {
        pendingReceipts.entrySet().removeIf(
                entry -> now - entry.getValue().createdAt() > RECEIPT_TTL_MILLIS);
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
                .forEach(entry -> pendingReceipts.remove(entry.getKey(), entry.getValue()));
    }

    private record CommandReceipt(long issuedAt, String commandId) {}
    private record ReceiptKey(String robotId, String commandId) {}
    private record PendingReceipt(long issuedAt, String gait, long createdAt, String state) {}
}
