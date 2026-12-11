package com.todayfish.backend.collection.request;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public final class RequestParameters {
    private RequestParameters() {
    }

    public static Map<String, Object> immutableCopy(Map<String, Object> parameters) {
        Objects.requireNonNull(parameters, "parameters");
        Map<String, Object> normalized = new HashMap<>();

        parameters.forEach((key, value) -> {
            validateKey(key);
            normalized.put(key, normalizeValue(key, value));
        });

        return Map.copyOf(normalized);
    }

    private static void validateKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Parameter key must not be blank");
        }
        validateText(key);
    }

    private static void validateText(String text) {
        if (text.indexOf('\0') >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
            throw new IllegalArgumentException("Invalid parameter text");
        }
    }

    private static Object normalizeValue(String key, Object value) {
        if (value instanceof String text) {
            validateText(text);
            return text;
        }

        if (value instanceof Integer || value instanceof Boolean) {
            return value;
        }

        if (value instanceof Long number) {
            if (number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE) {
                return number.intValue();
            }

            return number;
        }

        throw new IllegalArgumentException("Unsupported parameter value type: " + key);
    }
}
