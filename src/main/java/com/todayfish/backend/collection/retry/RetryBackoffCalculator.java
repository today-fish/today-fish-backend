package com.todayfish.backend.collection.retry;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

public class RetryBackoffCalculator {

    public Duration calculateBaseDelay(RetryPolicy policy, int attemptCount) {
        Objects.requireNonNull(policy, "RetryPolicy");

        if (attemptCount < 1) {
            throw new IllegalArgumentException("attemptCount must be positive: " + attemptCount);
        }

        Duration delay = policy.initialDelay();
        Duration maxDelay = policy.maxDelay();

        Duration halfMaxDelay = maxDelay.dividedBy(2);
        for (int i = 1; i < attemptCount; i++) {
            if (delay.compareTo(halfMaxDelay) > 0) {
                return maxDelay;
            }

            delay = delay.multipliedBy(2);
        }

        return delay;
    }

    public Duration calculateDelay(RetryPolicy policy, int attemptCount) {
        return calculateDelay(policy, attemptCount, ThreadLocalRandom.current());
    }

    public Duration calculateDelay(RetryPolicy policy, int attemptCount, RandomGenerator random) {
        Objects.requireNonNull(random, "random generator");

        Duration baseDelay = calculateBaseDelay(policy, attemptCount);
        Duration halfDelay = baseDelay.dividedBy(2);

        Duration safeLimit = Duration.ofNanos(Long.MAX_VALUE - 1L);

        if (halfDelay.compareTo(safeLimit) > 0) {
            long seconds = halfDelay.toSeconds();
            long randomSeconds = random.nextLong(0, seconds + 1);
            return baseDelay.minusSeconds(randomSeconds);
        }

        long nanos = halfDelay.toNanos();
        long randomNanos = random.nextLong(0, nanos + 1L);
        return baseDelay.minusNanos(randomNanos);
    }
}
