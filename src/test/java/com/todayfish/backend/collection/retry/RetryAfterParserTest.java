package com.todayfish.backend.collection.retry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RetryAfterParserTest {
    private final RetryAfterParser parser = new RetryAfterParser();

    private static final Instant NOW = Instant.parse("2026-12-18T12:58:00Z");

    @ParameterizedTest
    @CsvSource({
            "120, 120",
            "0, 0",
            "00120, 120",
            "' 120 ', 120"
    })
    void 초_단위_헤더를_해석한다(String retryAfter, long expectedSeconds) {
        Optional<Duration> actual = parser.parse(retryAfter, NOW);

        assertEquals(Optional.of(Duration.ofSeconds(expectedSeconds)), actual);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "-10", "12.5", "+120", "abc"})
    void 잘못된_헤더는_빈_Optional을_반환한다(String retryAfter) {
        Optional<Duration> actual = parser.parse(retryAfter, NOW);
        assertEquals(Optional.empty(), actual);
    }

    @Test
    void long_최대값까지_해석할_수_있다() {
        assertEquals(Optional.of(Duration.ofSeconds(Long.MAX_VALUE)),
                parser.parse(Long.toString(Long.MAX_VALUE), NOW));
    }

    @Test
    void long_범위를_초과하면_최대_대기_시간을_반환한다() {
        String retryAfter = "9223372036854775808";
        assertEquals(Optional.of(Duration.ofSeconds(Long.MAX_VALUE)),
                parser.parse(retryAfter, NOW));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Fri, 18 Dec 2026 13:00:00 GMT",
            "Friday, 18-Dec-26 13:00:00 GMT",
            "Fri Dec 18 13:00:00 2026"
    })
    void HTTP_날짜_형식을_해석한다(String retryAfter) {
        assertEquals(Optional.of(Duration.ofSeconds(120)), parser.parse(retryAfter, NOW));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Fri, 18 Dec 2026 12:58:00 GMT",
            "Fri, 18 Dec 2026 12:57:00 GMT"
    })
    void 현재_또는_과거_시각이면_대기_시간은_0이다(
            String retryAfter
    ) {
        assertEquals(Optional.of(Duration.ZERO), parser.parse(retryAfter, NOW));
    }

    @Test
    void 현재_시각은_null일_수_없다() {
        assertThrows(NullPointerException.class, () -> parser.parse("120", null));
    }

    @Test
    void asctime_형식의_한_자리_날짜도_해석한다() {
        Instant now = Instant.parse("2026-12-06T12:58:00Z");
        String retryAfter = "Sun Dec  6 13:00:00 2026";

        assertEquals(Optional.of(Duration.ofSeconds(120)), parser.parse(retryAfter, now));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Sunday, 06-Nov-94 08:49:37 GMT",
            "Sun Nov  6 08:49:37 1994"
    })
    void 과거_HTTP_날짜도_정상적으로_해석한다(String retryAfter) {
        assertEquals(Optional.of(Duration.ZERO), parser.parse(retryAfter, NOW));
    }

    @Test
    void 현재_시각의_초_미만_값도_반영한다() {
        Instant now = Instant.parse("2026-12-18T12:59:59.500Z");
        String retryAfter = "Fri, 18 Dec 2026 13:00:00 GMT";

        assertEquals(Optional.of(Duration.ofMillis(500)), parser.parse(retryAfter, now));
    }

    @ParameterizedTest
    @CsvSource({
            "'Friday, 18-Dec-76 12:57:59 GMT', 2076-12-18T12:57:59Z",
            "'Friday, 18-Dec-76 12:58:00 GMT', 2076-12-18T12:58:00Z"
    })
    void RFC850_날짜가_50년_경계_이내이면_미래_연도를_유지한다(String header, String expectedDate) {
        Duration expected = Duration.between(NOW, Instant.parse(expectedDate));

        assertEquals(Optional.of(expected), parser.parse(header, NOW));
    }

    @Test
    void RFC850_날짜가_50년_경계를_넘으면_100년_전으로_보정한다() {
        String header = "Saturday, 18-Dec-76 12:58:01 GMT";

        assertEquals(Optional.of(Duration.ZERO), parser.parse(header, NOW));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Thursday, 18-Dec-26 13:00:00 GMT",
            "Friday, 31-Feb-26 13:00:00 GMT"
    })
    void RFC850_요일이나_날짜가_잘못되면_빈_결과를_반환한다(String header) {
        assertEquals(Optional.empty(), parser.parse(header, NOW));
    }

}
