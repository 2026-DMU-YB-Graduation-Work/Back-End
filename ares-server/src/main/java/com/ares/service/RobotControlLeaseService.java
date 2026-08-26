package com.ares.service;

import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RobotControlLeaseService {

    private static final Duration LEASE_DURATION = Duration.ofSeconds(2);
    private final ConcurrentHashMap<String, Lease> leases = new ConcurrentHashMap<>();

    public boolean acquireOrRenew(String robotId, String username, String controlSession) {
        Instant now = Instant.now();
        Lease updated = leases.compute(robotId, (ignored, current) -> {
            if (current == null || current.expiresAt().isBefore(now)
                    || current.matches(username, controlSession)) {
                return new Lease(username, controlSession, now.plus(LEASE_DURATION));
            }
            return current;
        });
        return updated.matches(username, controlSession);
    }

    public boolean isOwner(String robotId, String username, String controlSession) {
        Lease lease = leases.get(robotId);
        if (lease == null) return false;
        if (lease.expiresAt().isBefore(Instant.now())) {
            leases.remove(robotId, lease);
            return false;
        }
        return lease.matches(username, controlSession);
    }

    public void release(String robotId, String username, String controlSession) {
        leases.computeIfPresent(robotId, (ignored, lease) ->
                lease.matches(username, controlSession) ? null : lease);
    }

    public void forceRelease(String robotId) {
        if (robotId != null) leases.remove(robotId);
    }

    private record Lease(String username, String controlSession, Instant expiresAt) {
        boolean matches(String candidateUsername, String candidateSession) {
            return username.equals(candidateUsername) && controlSession.equals(candidateSession);
        }
    }
}
