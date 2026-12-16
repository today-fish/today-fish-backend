package com.todayfish.backend.collection.retry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CollectionErrorCodeTest {

    @ParameterizedTest
    @CsvSource({
            "NETWORK_TIMEOUT, true",
            "NETWORK_ERROR, true",
            "HTTP_REQUEST_TIMEOUT, true",
            "HTTP_RATE_LIMITED, true",
            "HTTP_SERVER_ERROR, true",
            "JSON_PARSE_ERROR, true",
            "HTTP_AUTH_ERROR, false",
            "HTTP_CLIENT_ERROR, false",
            "HTTP_UNEXPECTED_STATUS, false",
            "PROVIDER_ERROR, false",
            "INVALID_RESPONSE, false",
            "INVALID_REQUEST, false",
            "TRANSPORT_ERROR, false",
            "UNEXPECTED_ERROR, false"
    })
    void 오류_코드별_재시도_가능_여부를_검증한다(CollectionErrorCode errorCode, boolean expected) {
        assertEquals(expected, errorCode.isRetryable());
    }

    @Test
    void 정의된_오류_코드의_개수를_검증한다() {
        assertEquals(14, CollectionErrorCode.values().length);
    }
}