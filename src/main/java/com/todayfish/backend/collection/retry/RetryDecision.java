package com.todayfish.backend.collection.retry;

import java.time.Duration;
import java.util.Objects;

public record RetryDecision(
        CollectionErrorCode errorCode,
        RetryDecisionReason reason,
        Duration delay
) {

    public RetryDecision {
        Objects.requireNonNull(errorCode, "errorCode");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(delay, "delay");

        if (reason == RetryDecisionReason.RETRY_ALLOWED) {
            if (!errorCode.isRetryable()) {
                throw new IllegalArgumentException("If retryable, error code must be retryable");
            }

            if (!delay.isPositive()) {
                throw new IllegalArgumentException("If retryable, delay must be positive");
            }
        } else {
            if (!delay.isZero()) {
                throw new IllegalArgumentException("If not retryable, delay must be zero");

            }
        }
    }

    public boolean shouldRetry() {
        return reason == RetryDecisionReason.RETRY_ALLOWED;
    }

    public static RetryDecision retry(CollectionErrorCode errorCode, Duration delay) {
        return new RetryDecision(errorCode, RetryDecisionReason.RETRY_ALLOWED, delay);
    }

    public static RetryDecision doNotRetry(CollectionErrorCode errorCode, RetryDecisionReason reason) {
        if (reason == RetryDecisionReason.RETRY_ALLOWED) {
            throw new IllegalArgumentException("Non-retry decision must have zero delay");
        }

        return new RetryDecision(errorCode, reason, Duration.ZERO);
    }


}
