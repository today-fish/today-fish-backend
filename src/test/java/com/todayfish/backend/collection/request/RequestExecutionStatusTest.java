package com.todayfish.backend.collection.request;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestExecutionStatusTest {

    @ParameterizedTest
    @EnumSource(
            value = RequestExecutionStatus.class,
            names = {
                    "SUCCEEDED",
                    "NO_DATA",
                    "EXCLUDED_BY_POLICY",
                    "FAILED_PERMANENT"
            }
    )
    void 종료_상태를_판별한다(RequestExecutionStatus status) {
        assertTrue(status.isTerminal());
    }

    @ParameterizedTest
    @EnumSource(
            value = RequestExecutionStatus.class,
            names = {
                    "PENDING",
                    "RUNNING",
                    "RETRY_PENDING"
            }
    )
    void 미종료_상태를_판별한다(RequestExecutionStatus status) {
        assertFalse(status.isTerminal());
    }
}