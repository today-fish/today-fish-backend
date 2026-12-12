package com.todayfish.backend.collection.retry;

import java.time.Duration;
import java.util.Objects;

public record RetryPolicy(
        int maxAttempts,
        Duration initialDelay,
        Duration maxDelay,
        Duration leaseDuration
) {

    public RetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be positive");
        }

        validatePositiveDuration(initialDelay, "initialDelay");
        validatePositiveDuration(maxDelay, "maxDelay");
        validatePositiveDuration(leaseDuration, "leaseDuration");

        if (initialDelay.compareTo(maxDelay) > 0) {
            throw new IllegalArgumentException("initialDelay must not exceed maxDelay");
        }
    }

    public boolean canStartAttempt(int attemptCount) {
        if (attemptCount < 0) {
            throw new IllegalArgumentException("attemptCount must not be negative");
        }

        return attemptCount < maxAttempts;
    }

    private static void validatePositiveDuration(
            Duration duration,
            String fieldName
    ) {
        Objects.requireNonNull(duration, fieldName);

        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("Duration - " + fieldName + " must be positive");
        }
    }
}