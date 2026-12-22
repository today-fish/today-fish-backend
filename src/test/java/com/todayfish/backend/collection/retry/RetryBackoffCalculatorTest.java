package com.todayfish.backend.collection.retry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;


public class RetryBackoffCalculatorTest {
    private final RetryBackoffCalculator calculator = new RetryBackoffCalculator();
    private final RetryPolicy policy = new RetryPolicy(
            3,
            Duration.ofSeconds(30),
            Duration.ofMinutes(5),
            Duration.ofSeconds(60)
    );

    @ParameterizedTest
    @CsvSource({
            "1, 30",
            "2, 60",
            "3, 120",
            "4, 240",
            "5, 300",
            "100, 300",
    })
    void 시도_횟수에_따라_기본_대기_시간을_계산한다(int attemptCount, long expectedSeconds) {
        Duration baseDelay = calculator.calculateBaseDelay(policy, attemptCount);
        assertEquals(Duration.ofSeconds(expectedSeconds), baseDelay);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void 시도_횟수는_양수여야_한다(int attemptCount) {
        assertThrows(IllegalArgumentException.class, () -> calculator.calculateBaseDelay(policy, attemptCount));
    }

    @Test
    void 정책은_null일_수_없다() {
        assertThrows(NullPointerException.class, () -> calculator.calculateBaseDelay(null, 3));
    }

    @Test
    void 최초_대기_시간이_최대_대기_시간과_같으면_유지한다() {
        RetryPolicy policy = new RetryPolicy(
                3,
                Duration.ofSeconds(30),
                Duration.ofSeconds(30),
                Duration.ofSeconds(60)
        );

        assertEquals(Duration.ofSeconds(30), calculator.calculateBaseDelay(policy, 1));
        assertEquals(Duration.ofSeconds(30), calculator.calculateBaseDelay(policy, 2));
    }

    @Test
    void 나노초_단위의_기본_대기_시간도_계산한다() {
        RetryPolicy policy = new RetryPolicy(
                3,
                Duration.ofMillis(500),
                Duration.ofMinutes(5),
                Duration.ofSeconds(60)
        );

        assertEquals(Duration.ofSeconds(1), calculator.calculateBaseDelay(policy, 2));
    }

    @Test
    void 대기_시간_증가_과정에서_Overflow를_방지한다() {
        Duration initialDelay = Duration.ofSeconds(Long.MAX_VALUE / 2 + 1);

        Duration maxDelay = Duration.ofSeconds(Long.MAX_VALUE);

        RetryPolicy largePolicy = new RetryPolicy(
                3,
                initialDelay,
                maxDelay,
                Duration.ofSeconds(60)
        );

        // TODO 9. 두 번째 시도 실패 후 대기 시간 검증
        assertEquals(maxDelay, calculator.calculateBaseDelay(largePolicy, 2));
    }

    @ParameterizedTest
    @CsvSource({
            "0, 30",
            "7000000000, 23",
            "15000000000, 15"
    })
    void Jitter를_적용한_대기_시간을_계산한다(
            long randomNanos,
            long expectedSeconds
    ) {
        // TODO 10. RandomGenerator Mock 생성
        RandomGenerator random = mock(RandomGenerator.class);

        // TODO 11. 난수 반환값 설정
        when(random.nextLong(0L, 15_000_000_001L)).thenReturn(randomNanos);

        // TODO 12. calculateDelay() 호출
        Duration delay = calculator.calculateDelay(policy, 1, random);

        // TODO 13. 기대값 검증
        assertEquals(Duration.ofSeconds(expectedSeconds), delay);
    }

    @Test
    void 최소_대기_시간이_1ns여도_양수를_유지한다() {
        RetryPolicy nanoPolicy = new RetryPolicy(
                3,
                Duration.ofNanos(1),
                Duration.ofSeconds(1),
                Duration.ofSeconds(60)
        );

        // TODO 14. Jitter 적용 후 1ns 유지 검증
        Duration result = calculator.calculateDelay(nanoPolicy, 1);
        assertEquals(Duration.ofNanos(1), result);
    }

    @Test
    void 매우_큰_Duration은_초_단위로_Jitter를_계산한다() {
        Duration largeDelay = Duration.ofSeconds(Long.MAX_VALUE);

        RetryPolicy largePolicy = new RetryPolicy(
                3,
                largeDelay,
                largeDelay,
                Duration.ofSeconds(60)
        );

        RandomGenerator random = mock(RandomGenerator.class);

        // TODO 15. 초 단위 난수 반환값 설정
        long seconds = largeDelay.dividedBy(2).toSeconds();
        long randomSeconds = 5L;

        when(random.nextLong(0L, seconds + 1L)).thenReturn(randomSeconds);

        Duration actual = calculator.calculateDelay(largePolicy, 1, random);

        // TODO 16. 계산 결과 검증
        assertEquals(largeDelay.minusSeconds(randomSeconds), actual);
    }

    @Test
    void 난수_생성기는_null일_수_없다() {
        // TODO 17. 예외 검증
        assertThrows(NullPointerException.class, () -> calculator.calculateDelay(policy, 3, null));
    }

    @Test
    void 나노초_난수_상한의_최대_허용값을_처리한다() {
        Duration halfDelay = Duration.ofNanos(Long.MAX_VALUE - 1L);
        Duration baseDelay = halfDelay.multipliedBy(2);
        RetryPolicy policy = new RetryPolicy(
                3,
                baseDelay,
                baseDelay,
                Duration.ofSeconds(60)
        );

        RandomGenerator random = mock(RandomGenerator.class);

        when(random.nextLong(0L, Long.MAX_VALUE)).thenReturn(Long.MAX_VALUE - 1L);

        assertEquals(halfDelay, calculator.calculateDelay(policy, 1, random));

    }

    @Test
    void 나노초_난수_상한이_Overflow일_경우_초_단위로_계산한다() {
        Duration halfDelay = Duration.ofNanos(Long.MAX_VALUE);
        Duration baseDelay = halfDelay.multipliedBy(2);

        RetryPolicy policy = new RetryPolicy(
                3,
                baseDelay,
                baseDelay,
                Duration.ofSeconds(60)
        );

        RandomGenerator random = mock(RandomGenerator.class);

        long seconds = halfDelay.toSeconds();

        when(random.nextLong(0, seconds + 1L)).thenReturn(seconds);
        Duration expected = baseDelay.minusSeconds(seconds);

        assertEquals(expected, calculator.calculateDelay(policy, 1, random));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 100})
    void 실제_Jitter_계산값은_허용_범위를_벗어나지_않는다(int attemptCount) {
        Duration baseDelay = calculator.calculateBaseDelay(policy, attemptCount);
        Duration minDelay = baseDelay.minus(baseDelay.dividedBy(2));
        Duration actual = calculator.calculateDelay(policy, attemptCount);


        assertAll(
                () -> assertTrue(actual.isPositive()),
                () -> assertTrue(actual.compareTo(minDelay) >= 0),
                () -> assertTrue(actual.compareTo(baseDelay) <= 0)
        );
    }
}

