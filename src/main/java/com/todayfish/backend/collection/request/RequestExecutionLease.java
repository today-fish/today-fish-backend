package com.todayfish.backend.collection.request;

import java.time.Instant;
import java.util.UUID;

public record RequestExecutionLease(
        UUID requestId,
        UUID leaseToken,
        Instant leaseUntil,
        int attemptCount
) {

}
