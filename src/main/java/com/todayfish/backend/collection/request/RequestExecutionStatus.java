package com.todayfish.backend.collection.request;

public enum RequestExecutionStatus {
    PENDING,
    RUNNING,
    RETRY_PENDING,
    SUCCEEDED,
    NO_DATA,
    EXCLUDED_BY_POLICY,
    FAILED_PERMANENT;

    public boolean isTerminal() {
        return switch (this) {
            case SUCCEEDED,
                 NO_DATA,
                 EXCLUDED_BY_POLICY,
                 FAILED_PERMANENT -> true;

            case PENDING,
                 RUNNING,
                 RETRY_PENDING -> false;
        };
    }
}