package com.todayfish.backend.collection.orchestration;

import com.todayfish.backend.collection.model.CollectionExecutionStatus;

import java.util.Objects;

public record JobExecutionOutcome(
        CollectionExecutionStatus status,
        String errorCode
) {
    public JobExecutionOutcome {
        Objects.requireNonNull(status, "status");

        switch (status) {
            case SUCCEEDED, PARTIAL_SUCCESS, FAILED -> {
            }
            default -> throw new IllegalArgumentException(
                    "Invalid execution outcome: " + status
            );
        }
    }

    public static JobExecutionOutcome succeeded() {
        return new JobExecutionOutcome(CollectionExecutionStatus.SUCCEEDED, null);
    }

    public static JobExecutionOutcome partialSuccess(String errorCode) {
        return new JobExecutionOutcome(CollectionExecutionStatus.PARTIAL_SUCCESS, errorCode);
    }

    public static JobExecutionOutcome failed(String errorCode) {
        return new JobExecutionOutcome(CollectionExecutionStatus.FAILED, errorCode);
    }
}
