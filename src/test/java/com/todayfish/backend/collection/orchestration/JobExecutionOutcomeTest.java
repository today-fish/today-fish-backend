package com.todayfish.backend.collection.orchestration;

import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;

class JobExecutionOutcomeTest {

    @Test
    void 성공한_작업의_실행_결과를_생성한다() {
        JobExecutionOutcome outcome =
                JobExecutionOutcome.succeeded();

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.SUCCEEDED,
                        outcome.status()
                ),
                () -> assertNull(outcome.errorCode())
        );
    }

    @Test
    void 부분_성공한_작업의_실행_결과를_생성한다() {
        JobExecutionOutcome outcome =
                JobExecutionOutcome.partialSuccess("PARTIAL_ERROR");

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.PARTIAL_SUCCESS,
                        outcome.status()
                ),
                () -> assertEquals(
                        "PARTIAL_ERROR",
                        outcome.errorCode()
                )
        );
    }

    @Test
    void 실패한_작업의_실행_결과를_생성한다() {
        JobExecutionOutcome outcome =
                JobExecutionOutcome.failed("API_TIMEOUT");

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.FAILED,
                        outcome.status()
                ),
                () -> assertEquals(
                        "API_TIMEOUT",
                        outcome.errorCode()
                )
        );
    }

    @ParameterizedTest
    @EnumSource(
            value = CollectionExecutionStatus.class,
            names = {"PENDING", "RUNNING", "CANCELED"}
    )
    void 허용되지_않는_실행_결과는_생성할_수_없다(
            CollectionExecutionStatus status
    ) {
        assertThrows(
                IllegalArgumentException.class,
                () -> new JobExecutionOutcome(status, null)
        );
    }

    @Test
    void 실행_결과의_상태가_null이면_예외가_발생한다() {
        assertThrows(
                NullPointerException.class,
                () -> new JobExecutionOutcome(null, null)
        );
    }
}