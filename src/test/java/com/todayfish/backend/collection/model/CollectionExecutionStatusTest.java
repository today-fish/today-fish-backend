package com.todayfish.backend.collection.model;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;

public class CollectionExecutionStatusTest {
    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"PENDING", "RUNNING"})
    void 미종료_상태는_false를_반환한다(CollectionExecutionStatus status) {
        assertFalse(status.isTerminal());
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class,
            names = {"SUCCEEDED", "PARTIAL_SUCCESS", "FAILED", "CANCELED"})
    void 종료_상태는_true를_반환한다(CollectionExecutionStatus status) {
        assertTrue(status.isTerminal());
    }
}
