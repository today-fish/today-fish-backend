package com.todayfish.backend.collection.model;

public enum CollectionExecutionStatus {
    PENDING,
    RUNNING,
    SUCCEEDED,
    PARTIAL_SUCCESS,
    FAILED,
    CANCELED;

    public boolean isTerminal() {
        return switch (this) {
            case PENDING, RUNNING, SUCCEEDED, PARTIAL_SUCCESS -> true;
            case FAILED, CANCELED -> false;
        };
    }
}
