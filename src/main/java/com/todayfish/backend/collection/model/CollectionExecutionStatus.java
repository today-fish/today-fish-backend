package com.todayfish.backend.collection.model;

public enum CollectionExecutionStatus {
    PENDING,
    RUNNING,
    SUCCEEDED,
    PARTIAL_SUCCESS,
    FAILED,
    CANCELED;

    // 실행이 종료되었는지 판단
    public boolean isTerminal() {
        return switch (this) {
            case PENDING, RUNNING -> false;
            case FAILED, CANCELED, SUCCEEDED, PARTIAL_SUCCESS -> true;
        };
    }
}
