package com.todayfish.backend.collection.retry;

import java.time.*;
import java.time.format.*;
import java.time.temporal.ChronoField;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

public class RetryAfterParser {

    private static final DateTimeFormatter ASCTIME_FORMATTER = DateTimeFormatter
            .ofPattern("EEE MMM d HH:mm:ss uuuu", Locale.ENGLISH)
            .withResolverStyle(ResolverStyle.STRICT)
            .withZone(ZoneOffset.UTC);

    public Optional<Duration> parse(String retryAfter, Instant now) {
        Objects.requireNonNull(now, "now");

        if (retryAfter == null || retryAfter.isBlank()) {
            return Optional.empty();
        }

        String value = retryAfter.trim();

        if (value.matches("[0-9]+")) {
            try {
                long seconds = Long.parseLong(value);
                return Optional.of(Duration.ofSeconds(seconds));
            } catch (NumberFormatException e) {
                return Optional.of(Duration.ofSeconds(Long.MAX_VALUE));
            }
        }

        try {
            return parseHttpDate(value, now).map(retryAt -> {
                Duration delay = Duration.between(now, retryAt);

                return delay.isNegative() ? Duration.ZERO : delay;
            });
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private Optional<Instant> parseHttpDate(String value, Instant now) {
        // IMF-fixdate
        try {
            return Optional.of(
                    ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
            );
        } catch (DateTimeParseException ignored) {

        }

        try {
            String normalized = value.replaceAll(" +", " ");
            return Optional.of(Instant.from(ASCTIME_FORMATTER.parse(normalized)));
        } catch (DateTimeParseException ignored) {

        }

        return parseRfc850Date(value, now);
    }

    private Optional<Instant> parseRfc850Date(String value, Instant now) {
        String[] parts = value.split(", ", 2);

        if (parts.length != 2) {
            return Optional.empty();
        }

        LocalDateTime cutoff = LocalDateTime
                .ofInstant(now, ZoneOffset.UTC)
                .plusYears(50);

        DateTimeFormatter formatter = new DateTimeFormatterBuilder()
                .appendPattern("dd-MMM-")
                .appendValueReduced(
                        ChronoField.YEAR,
                        2,
                        2,
                        cutoff.getYear() - 99
                )
                .appendPattern(" HH:mm:ss 'GMT'")
                .toFormatter(Locale.ENGLISH)
                .withResolverStyle(ResolverStyle.STRICT);

        try {
            LocalDateTime dateTime = LocalDateTime.parse(parts[1], formatter);

            if (dateTime.isAfter(cutoff)) {
                dateTime = dateTime.minusYears(100);
            }

            String weekday = dateTime.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH);

            if (!weekday.equals(parts[0])) {
                return Optional.empty();
            }

            return Optional.of(dateTime.toInstant(ZoneOffset.UTC));

        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }
}
