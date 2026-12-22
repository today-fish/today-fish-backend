package com.todayfish.backend.collection.retry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RetryDecisionMakerTest {

    private static final Instant NOW = Instant.parse("2026-12-18T12:00:00Z");

    private static final Instant DEADLINE = NOW.plusSeconds(600);

    private static final Duration BACKOFF_DELAY = Duration.ofSeconds(20);

    private static final RetryPolicy POLICY = new RetryPolicy(3, Duration.ofSeconds(30), Duration.ofMinutes(5), Duration.ofSeconds(60));

    private RetryBackoffCalculator backoffCalculator;
    private RetryAfterParser retryAfterParser;
    private RetryDecisionMaker decisionMaker;

    @BeforeEach
    void setUp() {
        backoffCalculator = mock(RetryBackoffCalculator.class);
        retryAfterParser = mock(RetryAfterParser.class);

        decisionMaker = new RetryDecisionMaker(backoffCalculator, retryAfterParser);
    }

    @Test
    void 필수_의존성은_null일_수_없다() {
        assertAll(
                () -> assertThrows(NullPointerException.class,
                        () -> new RetryDecisionMaker(null, retryAfterParser)),
                () -> assertThrows(NullPointerException.class,
                        () -> new RetryDecisionMaker(backoffCalculator, null))
        );
    }

    @Test
    void 실제_파서와_계산기를_연결해_더_긴_서버_대기_시간을_선택한다() {
        RetryDecisionMaker actualMaker = new RetryDecisionMaker(
                new RetryBackoffCalculator(), new RetryAfterParser()
        );

        RetryDecision decision = actualMaker.decide(
                POLICY, CollectionErrorCode.HTTP_RATE_LIMITED, 1, "120", NOW, DEADLINE
        );

        assertDecision(decision, CollectionErrorCode.HTTP_RATE_LIMITED,
                RetryDecisionReason.RETRY_ALLOWED, Duration.ofSeconds(120));
    }

    @Test
    void 필수_인자는_null일_수_없다() {
        assertAll(
                () -> assertThrows(NullPointerException.class,
                        () -> decisionMaker.decide(null, CollectionErrorCode.NETWORK_TIMEOUT, 1, null, NOW, DEADLINE)),
                () -> assertThrows(NullPointerException.class,
                        () -> decisionMaker.decide(POLICY, null, 1, null, NOW, DEADLINE)),
                () -> assertThrows(NullPointerException.class,
                        () -> decisionMaker.decide(POLICY, CollectionErrorCode.NETWORK_TIMEOUT, 1, null, null, DEADLINE)),
                () -> assertThrows(NullPointerException.class,
                        () -> decisionMaker.decide(POLICY, CollectionErrorCode.NETWORK_TIMEOUT, 1, null, NOW, null))
        );
        verifyNoInteractions(backoffCalculator, retryAfterParser);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void 시도_횟수는_양수여야_한다(int attemptCount) {
        assertThrows(IllegalArgumentException.class, () -> decide(CollectionErrorCode.NETWORK_TIMEOUT, attemptCount, null));

        verifyNoInteractions(backoffCalculator, retryAfterParser);
    }

    @Test
    void 재시도_가능한_오류는_계산된_대기_시간으로_재시도를_허용한다() {
        // given
        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);

        // when
        RetryDecision decision = decide(CollectionErrorCode.NETWORK_TIMEOUT, 1, null);

        // then
        assertDecision(
                decision,
                CollectionErrorCode.NETWORK_TIMEOUT,
                RetryDecisionReason.RETRY_ALLOWED,
                BACKOFF_DELAY
        );

        verify(backoffCalculator).calculateDelay(POLICY, 1);
        verifyNoInteractions(retryAfterParser);
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 4})
    void 최대_시도_횟수에_도달하면_재시도하지_않는다(int attemptCount) {
        RetryDecision decision = decide(CollectionErrorCode.NETWORK_TIMEOUT, attemptCount, null);

        assertDoNotRetry(decision, CollectionErrorCode.NETWORK_TIMEOUT, RetryDecisionReason.MAX_ATTEMPTS_REACHED);

        verifyNoInteractions(backoffCalculator, retryAfterParser);
    }

    @Test
    void 최대_시도_횟수가_1이면_최초_실패_후_재시도하지_않는다() {
        RetryPolicy policy = new RetryPolicy(1, POLICY.initialDelay(), POLICY.maxDelay(), POLICY.leaseDuration());
        RetryDecision decision = decisionMaker.decide(
                policy,
                CollectionErrorCode.NETWORK_TIMEOUT,
                1,
                null,
                NOW,
                DEADLINE
        );

        assertDoNotRetry(decision, CollectionErrorCode.NETWORK_TIMEOUT, RetryDecisionReason.MAX_ATTEMPTS_REACHED);

        verifyNoInteractions(backoffCalculator, retryAfterParser);
    }

    @ParameterizedTest
    @EnumSource(value = CollectionErrorCode.class,
            names = {"HTTP_AUTH_ERROR",
                    "HTTP_CLIENT_ERROR",
                    "HTTP_UNEXPECTED_STATUS",
                    "PROVIDER_ERROR",
                    "INVALID_RESPONSE",
                    "TRANSPORT_ERROR",
                    "UNEXPECTED_ERROR"}
    )
    void 재시도_불가능한_오류는_재시도하지_않는다(CollectionErrorCode errorCode) {
        RetryDecision decision = decide(errorCode, 1, null);

        assertDoNotRetry(decision, errorCode, RetryDecisionReason.NON_RETRYABLE_ERROR);

        verifyNoInteractions(backoffCalculator, retryAfterParser);
    }

    @ParameterizedTest
    @EnumSource(value = CollectionErrorCode.class, names = {"NETWORK_TIMEOUT", "HTTP_AUTH_ERROR", "JSON_PARSE_ERROR"})
    void 최대_시도_횟수_제한을_오류_유형보다_먼저_판단한다(CollectionErrorCode errorCode) {
        RetryDecision decision = decide(errorCode, POLICY.maxAttempts(), null);

        assertDoNotRetry(decision, errorCode, RetryDecisionReason.MAX_ATTEMPTS_REACHED);
        verifyNoInteractions(backoffCalculator, retryAfterParser);
    }

    @Test
    void JSON_파싱_오류는_최초_실패_후_재시도를_허용한다() {
        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);

        RetryDecision decision = decide(CollectionErrorCode.JSON_PARSE_ERROR, 1, null);
        assertDecision(decision, CollectionErrorCode.JSON_PARSE_ERROR, RetryDecisionReason.RETRY_ALLOWED, BACKOFF_DELAY);

        verify(backoffCalculator).calculateDelay(POLICY, 1);
        verifyNoInteractions(retryAfterParser);
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 5, 10})
    void JSON_파싱_오류는_최대_시도_정책과_관계없이_두번째_실패_후_재시도하지_않는다(int maxAttempts) {
        RetryPolicy policy = new RetryPolicy(maxAttempts, POLICY.initialDelay(), POLICY.maxDelay(), POLICY.leaseDuration());
        RetryDecision decision = decisionMaker.decide(policy, CollectionErrorCode.JSON_PARSE_ERROR, 2, null, NOW, DEADLINE);

        assertDoNotRetry(decision, CollectionErrorCode.JSON_PARSE_ERROR, RetryDecisionReason.JSON_PARSE_RETRY_LIMIT_REACHED);
        verifyNoInteractions(backoffCalculator, retryAfterParser);
    }

    @ParameterizedTest
    @EnumSource(value = CollectionErrorCode.class, names = {"HTTP_RATE_LIMITED", "HTTP_SERVER_ERROR"})
    void 서버가_요구한_대기_시간이_더_길면_RetryAfter를_사용한다(CollectionErrorCode errorCode) {
        Duration retryAfterDelay = Duration.ofSeconds(120);

        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);
        when(retryAfterParser.parse("120", NOW)).thenReturn(Optional.of(retryAfterDelay));

        RetryDecision decision = decide(errorCode, 1, "120");
        assertDecision(decision, errorCode, RetryDecisionReason.RETRY_ALLOWED, retryAfterDelay);

        verify(backoffCalculator).calculateDelay(POLICY, 1);
        verify(retryAfterParser).parse("120", NOW);
    }

    @ParameterizedTest
    @CsvSource({"0, 20", "10, 20", "20, 20", "30, 30", "120, 120", "300, 300", "500, 500"})
    void Backoff와_RetryAfter_중_더_긴_대기_시간을_선택한다(long retryAfterSeconds, long expectedSeconds) {
        String retryAfter = Long.toString(retryAfterSeconds);

        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);
        when(retryAfterParser.parse(retryAfter, NOW)).thenReturn(Optional.of(Duration.ofSeconds(retryAfterSeconds)));

        RetryDecision decision = decide(CollectionErrorCode.HTTP_RATE_LIMITED, 1, retryAfter);
        assertDecision(
                decision,
                CollectionErrorCode.HTTP_RATE_LIMITED,
                RetryDecisionReason.RETRY_ALLOWED,
                Duration.ofSeconds(expectedSeconds)
        );
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "abc", "-10"})
    void RetryAfter를_해석할_수_없으면_Backoff를_사용한다(String retryAfter) {
        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);
        when(retryAfterParser.parse(retryAfter, NOW)).thenReturn(Optional.empty());

        RetryDecision decision = decide(CollectionErrorCode.HTTP_RATE_LIMITED, 1, retryAfter);

        assertDecision(
                decision,
                CollectionErrorCode.HTTP_RATE_LIMITED,
                RetryDecisionReason.RETRY_ALLOWED,
                BACKOFF_DELAY
        );
        verify(retryAfterParser).parse(retryAfter, NOW);
    }

    @Test
    void RetryAfter가_최대_Backoff_대기_시간을_초과해도_유지한다() {
        Duration retryAfterDelay = Duration.ofSeconds(500);

        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);
        when(retryAfterParser.parse("500", NOW)).thenReturn(Optional.of(retryAfterDelay));
        RetryDecision decision = decide(CollectionErrorCode.HTTP_RATE_LIMITED, 1, "500");

        assertDecision(
                decision,
                CollectionErrorCode.HTTP_RATE_LIMITED,
                RetryDecisionReason.RETRY_ALLOWED,
                retryAfterDelay
        );
        assertTrue(decision.delay().compareTo(POLICY.maxDelay()) > 0);
    }

    @ParameterizedTest
    @EnumSource(
            value = CollectionErrorCode.class,
            names = {"NETWORK_TIMEOUT",
                    "NETWORK_ERROR",
                    "HTTP_REQUEST_TIMEOUT",
                    "JSON_PARSE_ERROR"}
    )
    void RetryAfter_적용_대상이_아니면_헤더를_해석하지_않는다(CollectionErrorCode errorCode) {
        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);
        RetryDecision decision = decide(errorCode, 1, "120");
        assertDecision(decision, errorCode, RetryDecisionReason.RETRY_ALLOWED, BACKOFF_DELAY);
        verifyNoInteractions(retryAfterParser);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void 현재_시각이_Deadline에_도달하거나_초과하면_재시도하지_않는다(long remainingSeconds) {
        Instant deadline = NOW.plusSeconds(remainingSeconds);
        RetryDecision decision = decisionMaker.decide(
                POLICY,
                CollectionErrorCode.NETWORK_TIMEOUT,
                1,
                null,
                NOW,
                deadline
        );
        assertDoNotRetry(decision, CollectionErrorCode.NETWORK_TIMEOUT, RetryDecisionReason.DEADLINE_EXCEEDED);
        verifyNoInteractions(backoffCalculator, retryAfterParser);
    }

    @ParameterizedTest
    @CsvSource({"19, false", "20, false", "21, true", "60, true"})
    void 대기_시간이_Deadline_이전에_종료되는_경우에만_재시도한다(long remainingSeconds, boolean expected) {
        Instant deadline = NOW.plusSeconds(remainingSeconds);

        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);

        RetryDecision decision = decisionMaker.decide(POLICY, CollectionErrorCode.NETWORK_TIMEOUT, 1, null, NOW, deadline);

        assertEquals(expected, decision.shouldRetry());

        if (expected) {
            assertDecision(decision, CollectionErrorCode.NETWORK_TIMEOUT, RetryDecisionReason.RETRY_ALLOWED, BACKOFF_DELAY);
        } else {
            assertDoNotRetry(decision, CollectionErrorCode.NETWORK_TIMEOUT, RetryDecisionReason.DEADLINE_EXCEEDED);
        }
    }

    @Test
    void 재시도_예정_시각이_Deadline보다_1ns_이전이면_허용한다() {
        Instant deadline = NOW.plus(BACKOFF_DELAY).plusNanos(1);

        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);

        RetryDecision decision = decisionMaker.decide(POLICY, CollectionErrorCode.NETWORK_TIMEOUT, 1, null, NOW, deadline);
        assertDecision(decision, CollectionErrorCode.NETWORK_TIMEOUT, RetryDecisionReason.RETRY_ALLOWED, BACKOFF_DELAY);
    }

    @ParameterizedTest
    @ValueSource(longs = {600, 601})
    void RetryAfter가_남은_실행_가능_시간_이상이면_재시도하지_않는다(long retryAfterSeconds) {
        String retryAfter = Long.toString(retryAfterSeconds);

        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);
        when(retryAfterParser.parse(retryAfter, NOW)).
                thenReturn(Optional.of(Duration.ofSeconds(retryAfterSeconds)));

        RetryDecision decision = decide(CollectionErrorCode.HTTP_RATE_LIMITED, 1, retryAfter);

        assertDoNotRetry(decision, CollectionErrorCode.HTTP_RATE_LIMITED, RetryDecisionReason.DEADLINE_EXCEEDED);
    }

    @Test
    void 매우_큰_RetryAfter도_Overflow_없이_재시도를_거부한다() {
        String retryAfter = "9223372036854775808";

        Duration largeDelay = Duration.ofSeconds(Long.MAX_VALUE);

        when(backoffCalculator.calculateDelay(POLICY, 1)).thenReturn(BACKOFF_DELAY);
        when(retryAfterParser.parse(retryAfter, NOW)).thenReturn(Optional.of(largeDelay));

        RetryDecision decision = assertDoesNotThrow(() -> decide(CollectionErrorCode.HTTP_RATE_LIMITED, 1, retryAfter));
        assertDoNotRetry(decision, CollectionErrorCode.HTTP_RATE_LIMITED, RetryDecisionReason.DEADLINE_EXCEEDED);
    }

    private RetryDecision decide(CollectionErrorCode errorCode, int attemptCount, String retryAfter) {
        return decisionMaker.decide(POLICY, errorCode, attemptCount, retryAfter, NOW, DEADLINE);
    }

    private void assertDecision(RetryDecision decision, CollectionErrorCode expectedErrorCode, RetryDecisionReason expectedReason, Duration expectedDelay) {
        assertAll(
                () -> assertEquals(expectedErrorCode, decision.errorCode()),
                () -> assertEquals(expectedReason, decision.reason()),
                () -> assertEquals(expectedDelay, decision.delay()),
                () -> assertEquals(expectedReason == RetryDecisionReason.RETRY_ALLOWED, decision.shouldRetry())
        );
    }

    private void assertDoNotRetry(RetryDecision decision, CollectionErrorCode errorCode, RetryDecisionReason reason) {
        assertDecision(decision, errorCode, reason, Duration.ZERO);
    }
}
