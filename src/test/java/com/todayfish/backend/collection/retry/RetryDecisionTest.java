package com.todayfish.backend.collection.retry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class RetryDecisionTest {

    @Test
    void 재시도_허용_결과를_생성한다() {
        RetryDecision decision = RetryDecision.retry(
                CollectionErrorCode.NETWORK_TIMEOUT,
                Duration.ofSeconds(30)
        );

        assertAll(
                () -> assertEquals(
                        CollectionErrorCode.NETWORK_TIMEOUT,
                        decision.errorCode()
                ),
                () -> assertEquals(
                        RetryDecisionReason.RETRY_ALLOWED,
                        decision.reason()
                ),
                () -> assertEquals(
                        Duration.ofSeconds(30),
                        decision.delay()
                ),
                () -> assertTrue(decision.shouldRetry())
        );
    }

    @ParameterizedTest
    @CsvSource({
            "HTTP_AUTH_ERROR, NON_RETRYABLE_ERROR",
            "NETWORK_TIMEOUT, MAX_ATTEMPTS_REACHED",
            "JSON_PARSE_ERROR, JSON_PARSE_RETRY_LIMIT_REACHED",
            "NETWORK_TIMEOUT, DEADLINE_EXCEEDED"
    })
    void 재시도_불허_결과를_생성한다(
            CollectionErrorCode errorCode,
            RetryDecisionReason reason
    ) {
        RetryDecision decision =
                RetryDecision.doNotRetry(errorCode, reason);

        assertAll(
                () -> assertEquals(errorCode, decision.errorCode()),
                () -> assertEquals(reason, decision.reason()),
                () -> assertEquals(Duration.ZERO, decision.delay()),
                () -> assertFalse(decision.shouldRetry())
        );
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void 재시도_허용시_대기_시간은_양수여야_한다(long seconds) {
        assertThrows(
                IllegalArgumentException.class,
                () -> RetryDecision.retry(
                        CollectionErrorCode.NETWORK_TIMEOUT,
                        Duration.ofSeconds(seconds)
                )
        );
    }

    @Test
    void 재시도_불가능한_오류는_재시도를_허용할_수_없다() {
        assertThrows(
                IllegalArgumentException.class,
                () -> RetryDecision.retry(
                        CollectionErrorCode.HTTP_AUTH_ERROR,
                        Duration.ofSeconds(30)
                )
        );
    }

    @ParameterizedTest
    @ValueSource(longs = {1, -1})
    void 재시도_불허시_대기_시간은_0이어야_한다(long seconds) {
        assertThrows(
                IllegalArgumentException.class,
                () -> new RetryDecision(
                        CollectionErrorCode.NETWORK_TIMEOUT,
                        RetryDecisionReason.MAX_ATTEMPTS_REACHED,
                        Duration.ofSeconds(seconds)
                )
        );
    }

    @Test
    void 재시도_불허_결과에_RETRY_ALLOWED를_사용할_수_없다() {
        assertThrows(
                IllegalArgumentException.class,
                () -> RetryDecision.doNotRetry(
                        CollectionErrorCode.NETWORK_TIMEOUT,
                        RetryDecisionReason.RETRY_ALLOWED
                )
        );
    }

    @Test
    void 필수_필드는_null일_수_없다() {
        assertAll(
                () -> assertThrows(NullPointerException.class,
                        () -> new RetryDecision(
                                null,
                                RetryDecisionReason.RETRY_ALLOWED,
                                Duration.ofSeconds(30)
                        )
                ),
                () -> assertThrows(NullPointerException.class,
                        () -> new RetryDecision(
                                CollectionErrorCode.NETWORK_TIMEOUT,
                                null,
                                Duration.ofSeconds(30)
                        )
                ),
                () -> assertThrows(NullPointerException.class,
                        () -> new RetryDecision(
                                CollectionErrorCode.NETWORK_TIMEOUT,
                                RetryDecisionReason.RETRY_ALLOWED,
                                null
                        )
                )
        );
    }
}