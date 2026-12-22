package com.todayfish.backend.collection.retry;

public enum RetryDecisionReason {
    RETRY_ALLOWED,
    NON_RETRYABLE_ERROR,
    MAX_ATTEMPTS_REACHED,
    JSON_PARSE_RETRY_LIMIT_REACHED,
    DEADLINE_EXCEEDED
}
