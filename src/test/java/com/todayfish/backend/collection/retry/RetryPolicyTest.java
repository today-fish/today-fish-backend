package com.todayfish.backend.collection.retry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class RetryPolicyTest {

    private static final Duration INITIAL_DELAY = Duration.ofSeconds(30);
    private static final Duration MAX_DELAY = Duration.ofMinutes(5);
    private static final Duration LEASE_DURATION = Duration.ofSeconds(60);

    private RetryPolicy createPolicy(int maxAttempts) {
        return new RetryPolicy(
                maxAttempts,
                INITIAL_DELAY,
                MAX_DELAY,
                LEASE_DURATION
        );
    }

    @Test
    void 유효한_설정으로_정책을_생성한다() {
        // given & when
        RetryPolicy policy = createPolicy(3);

        // then
        assertAll(
                () -> assertEquals(3, policy.maxAttempts()),
                () -> assertEquals(INITIAL_DELAY, policy.initialDelay()),
                () -> assertEquals(MAX_DELAY, policy.maxDelay()),
                () -> assertEquals(LEASE_DURATION, policy.leaseDuration())
        );
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void 최대_시도_횟수는_양수여야_한다(int maxAttempts) {
        assertThrows(IllegalArgumentException.class, () -> createPolicy(maxAttempts));
    }

    @Test
    void Duration은_null일_수_없다() {
        assertAll(
                () -> assertThrows(NullPointerException.class,
                        () -> new RetryPolicy(3, null, MAX_DELAY, LEASE_DURATION)),
                () -> assertThrows(NullPointerException.class,
                        () -> new RetryPolicy(3, INITIAL_DELAY, null, LEASE_DURATION)),
                () -> assertThrows(NullPointerException.class,
                        () -> new RetryPolicy(3, INITIAL_DELAY, MAX_DELAY, null))
        );
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void Duration은_양수여야_한다(long seconds) {
        // given
        Duration invalid = Duration.ofSeconds(seconds);

        assertAll(
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new RetryPolicy(3, invalid, MAX_DELAY, LEASE_DURATION)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new RetryPolicy(3, INITIAL_DELAY, invalid, LEASE_DURATION)),
                () -> assertThrows(IllegalArgumentException.class,
                        () -> new RetryPolicy(3, INITIAL_DELAY, MAX_DELAY, invalid))
        );


    }

    @Test
    void 초_미만의_양수_Duration도_허용한다() {
        Duration duration = Duration.ofMillis(500);
        assertDoesNotThrow(() -> new RetryPolicy(3, duration, MAX_DELAY, LEASE_DURATION));
    }

    @Test
    void 모든_시간_설정은_1나노초도_허용한다() {
        Duration minimum = Duration.ofNanos(1);

        RetryPolicy policy = new RetryPolicy(3, minimum, minimum, minimum);

        assertAll(
                () -> assertEquals(minimum, policy.initialDelay()),
                () -> assertEquals(minimum, policy.maxDelay()),
                () -> assertEquals(minimum, policy.leaseDuration())
        );
    }

    @Test
    void 최초_대기_시간은_최대_대기_시간을_초과할_수_없다() {
        Duration maxDelay = INITIAL_DELAY.minusSeconds(10);

        assertThrows(IllegalArgumentException.class, () -> new RetryPolicy(3, INITIAL_DELAY, maxDelay, LEASE_DURATION));
    }

    @Test
    void 최초_대기_시간과_최대_대기_시간은_같을_수_있다() {
        RetryPolicy policy = new RetryPolicy(3, INITIAL_DELAY, INITIAL_DELAY, LEASE_DURATION);

        assertEquals(policy.initialDelay(), policy.maxDelay());
    }

    @Test
    void 최초_대기_시간이_1나노초라도_더_길면_거부한다() {
        Duration maxDelay = Duration.ofSeconds(1);

        assertThrows(
                IllegalArgumentException.class,
                () -> new RetryPolicy(3, maxDelay.plusNanos(1), maxDelay, LEASE_DURATION)
        );
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void 최대_시도_횟수_미만이면_실행할_수_있다(int attemptCount) {
        RetryPolicy policy = createPolicy(3);
        assertTrue(policy.canStartAttempt(attemptCount));
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 4})
    void 최대_시도_횟수에_도달하면_실행할_수_없다(int attemptCount) {
        RetryPolicy policy = createPolicy(3);
        assertFalse(policy.canStartAttempt(attemptCount));
    }

    @Test
    void 시도_횟수는_음수일_수_없다() {
        RetryPolicy policy = createPolicy(3);
        assertThrows(IllegalArgumentException.class, () -> policy.canStartAttempt(-1));
    }

    @Test
    void 최대_시도_횟수가_1이면_최초_실행만_가능하다() {
        RetryPolicy policy = createPolicy(1);

        assertAll(
                () -> assertFalse(policy.canStartAttempt(1)),
                () -> assertTrue(policy.canStartAttempt(0))
        );
    }

    @Test
    void 최대_정수_시도_횟수에서도_경계를_판단한다() {
        RetryPolicy policy = createPolicy(Integer.MAX_VALUE);

        assertAll(
                () -> assertTrue(policy.canStartAttempt(Integer.MAX_VALUE - 1)),
                () -> assertFalse(policy.canStartAttempt(Integer.MAX_VALUE))
        );
    }
}
