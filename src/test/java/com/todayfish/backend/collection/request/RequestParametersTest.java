package com.todayfish.backend.collection.request;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RequestParametersTest {
    @Test
    void 요청_파라미터를_불변_Map으로_변환한다() {
        Map<String, Object> source = new HashMap<>();
        source.put("pageNo", 1);

        Map<String, Object> result = RequestParameters.immutableCopy(source);
        source.put("pageNo", 2);

        assertEquals(1, result.get("pageNo"));
        assertThrows(UnsupportedOperationException.class, () -> result.put("pageNo", 3));
    }

    @Test
    void Integer_범위의_Long을_Integer로_정규화한다() {
        Map<String, Object> result = RequestParameters.immutableCopy(Map.of("pageNo", 1L));

        assertInstanceOf(Integer.class, result.get("pageNo"));
        assertEquals(1, result.get("pageNo"));
    }

    @Test
    void Integer_범위를_초과하면_Long을_유지한다() {
        Map<String, Object> result = RequestParameters.immutableCopy(Map.of("value", 10_000_000_000L));

        assertInstanceOf(Long.class, result.get("value"));
    }

    @Test
    void 중첩_Map을_허용하지_않는다() {
        assertThrows(IllegalArgumentException.class,
                () -> RequestParameters.immutableCopy(Map.of("nested", Map.of("pageNo", 1))));
    }

    @Test
    void List를_허용하지_않는다() {
        assertThrows(IllegalArgumentException.class,
                () -> RequestParameters.immutableCopy(Map.of("values", List.of(1, 2))));
    }

    @Test
    void 실수형_파라미터를_허용하지_않는다() {
        assertThrows(IllegalArgumentException.class,
                () -> RequestParameters.immutableCopy(Map.of("value", 1.5)));
    }

    @Test
    void null_값을_허용하지_않는다() {
        Map<String, Object> params = new HashMap<>();
        params.put("pageNo", null);

        assertThrows(IllegalArgumentException.class,
                () -> RequestParameters.immutableCopy(params));
    }

    @Test
    void 공백_키를_허용하지_않는다() {
        assertThrows(IllegalArgumentException.class,
                () -> RequestParameters.immutableCopy(Map.of(" ", 1)));
    }
}