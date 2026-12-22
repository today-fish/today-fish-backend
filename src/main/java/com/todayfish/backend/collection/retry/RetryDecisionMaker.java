package com.todayfish.backend.collection.retry;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

public class RetryDecisionMaker {
    // JSON 파싱 오류는 최초 실행을 포함해 최대 두 번 시도한다.
    private static final int JSON_PARSE_MAX_ATTEMPTS = 2;

    private final RetryBackoffCalculator backoffCalculator;
    private final RetryAfterParser retryAfterParser;

    public RetryDecisionMaker(RetryBackoffCalculator backoffCalculator, RetryAfterParser retryAfterParser) {
        this.backoffCalculator = Objects.requireNonNull(backoffCalculator, "backoffCalculator");
        this.retryAfterParser = Objects.requireNonNull(retryAfterParser, "retryAfterParser");
    }

    public RetryDecision decide(
            RetryPolicy policy,
            CollectionErrorCode errorCode,
            int attemptCount,
            String retryAfter,
            Instant now,
            Instant deadline
    ) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(errorCode, "errorCode");
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(deadline, "deadline");

        if (attemptCount < 1) {
            throw new IllegalArgumentException("attemptCount must to be positive");
        }

        if (!policy.canStartAttempt(attemptCount)) {
            return RetryDecision.doNotRetry(errorCode, RetryDecisionReason.MAX_ATTEMPTS_REACHED);
        }

        if (!errorCode.isRetryable()) {
            return RetryDecision.doNotRetry(errorCode, RetryDecisionReason.NON_RETRYABLE_ERROR);
        }

        if (errorCode == CollectionErrorCode.JSON_PARSE_ERROR && attemptCount >= JSON_PARSE_MAX_ATTEMPTS) {
            return RetryDecision.doNotRetry(errorCode, RetryDecisionReason.JSON_PARSE_RETRY_LIMIT_REACHED);
        }

        if (!now.isBefore(deadline)) {
            return RetryDecision.doNotRetry(errorCode, RetryDecisionReason.DEADLINE_EXCEEDED);
        }

        Duration delay = backoffCalculator.calculateDelay(policy, attemptCount);

        if (errorCode == CollectionErrorCode.HTTP_RATE_LIMITED ||
                errorCode == CollectionErrorCode.HTTP_SERVER_ERROR) {
            Optional<Duration> retryAfterDelay = retryAfterParser.parse(retryAfter, now);

            if (retryAfterDelay.isPresent() && retryAfterDelay.get().compareTo(delay) > 0) {
                delay = retryAfterDelay.get();
            }
        }

        // 시각 덧셈의 오버플로를 피하도록 남은 시간과 비교한다.
        Duration remainingTime = Duration.between(now, deadline);
        if (delay.compareTo(remainingTime) >= 0) {
            return RetryDecision.doNotRetry(errorCode, RetryDecisionReason.DEADLINE_EXCEEDED);
        }

        return RetryDecision.retry(errorCode, delay);

    }
}
