package com.ares.security;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class LoginAttemptGuard {

    private static final int MAX_FAILURES = 5;
    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final int MAX_ENTRIES = 10_000;

    private final ConcurrentHashMap<String, Attempt> attempts = new ConcurrentHashMap<>();

    public void checkAllowed(String key) {
        Attempt attempt = attempts.get(key);
        if (attempt == null) return;
        if (attempt.expiresAt().isBefore(Instant.now())) {
            attempts.remove(key, attempt);
            return;
        }
        if (attempt.failures() >= MAX_FAILURES) {
            throw new IllegalArgumentException("요청이 너무 많습니다. 잠시 후 다시 시도해주세요.");
        }
    }

    public void recordFailure(String key) {
        Instant now = Instant.now();
        if (!attempts.containsKey(key) && attempts.size() >= MAX_ENTRIES) {
            var keys = attempts.keys();
            if (keys.hasMoreElements()) attempts.remove(keys.nextElement());
        }
        attempts.compute(key, (ignored, current) -> {
            if (current == null || current.expiresAt().isBefore(now)) {
                return new Attempt(1, now.plus(WINDOW));
            }
            return new Attempt(current.failures() + 1, current.expiresAt());
        });
        attempts.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
    }

    public void recordSuccess(String key) {
        attempts.remove(key);
    }

    private record Attempt(int failures, Instant expiresAt) {}
}
