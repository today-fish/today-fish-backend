package com.todayfish.backend.collection.retry;

import com.todayfish.backend.collection.model.Dataset;
import com.todayfish.backend.collection.publicapi.at.AtApiClient;
import com.todayfish.backend.collection.publicapi.at.AtCollector;
import com.todayfish.backend.collection.publicapi.at.AtResponseParser;
import com.todayfish.backend.collection.publicapi.exception.CollectionResponseException;
import com.todayfish.backend.collection.publicapi.exception.CollectionResponseException.FailureType;
import com.todayfish.backend.collection.publicapi.kmi.KmiApiClient;
import com.todayfish.backend.collection.publicapi.kmi.KmiApiOperation;
import com.todayfish.backend.collection.publicapi.kmi.KmiCollector;
import com.todayfish.backend.collection.publicapi.kmi.KmiResponseParser;
import com.todayfish.backend.collection.publicapi.model.CollectionRequestCommand;
import com.todayfish.backend.collection.publicapi.model.RawApiResponse;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.json.JsonMapper;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.todayfish.backend.collection.retry.CollectionErrorCode.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CollectionErrorClassifierTest {

    private final CollectionErrorClassifier classifier = new CollectionErrorClassifier();

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    private RawApiResponse createRawResponse(int statusCode) {
        return new RawApiResponse(
                URI.create("https://example.com/api"),
                Map.of(),
                statusCode,
                "application/json",
                new byte[0]
        );
    }

    private CollectionResponseException createResponseException(FailureType failureType, int statusCode, Throwable cause) {
        return new CollectionResponseException(
                failureType,
                "Collection response error",
                createRawResponse(statusCode),
                cause
        );
    }

    private ResourceAccessException createNetworkException(IOException cause) {
        return new ResourceAccessException("Network access failed", cause);
    }

    private RawApiResponse createRawResponse(String body) {
        return new RawApiResponse(
                URI.create("https://example.com/api"),
                Map.of(),
                200,
                "application/json",
                body.getBytes(StandardCharsets.UTF_8)
        );
    }

    // ==================================================
    // 기본 예외 분류
    // ==================================================

    @Nested
    class BasicExceptionTest {

        @Test
        void null_예외는_허용하지_않는다() {
            assertThrows(NullPointerException.class, () -> classifier.classify(null));
        }

        @Test
        void 잘못된_요청_인자를_분류한다() {
            IllegalArgumentException exception = new IllegalArgumentException("Invalid parameter");

            assertEquals(INVALID_REQUEST, classifier.classify(exception));
        }

        @Test
        void 예상하지_못한_RuntimeException을_분류한다() {
            RuntimeException exception = new RuntimeException("Unexpected error");

            assertEquals(UNEXPECTED_ERROR, classifier.classify(exception));
        }

        @Test
        void IllegalStateException은_예상하지_못한_오류로_분류한다() {
            IllegalStateException exception = new IllegalStateException("Invalid state");

            assertEquals(UNEXPECTED_ERROR, classifier.classify(exception));
        }
    }

    // ==================================================
    // HTTP 상태 코드 분류
    // ==================================================

    @Nested
    class HttpErrorTest {

        @ParameterizedTest
        @CsvSource({"100, HTTP_UNEXPECTED_STATUS",
                "200, HTTP_UNEXPECTED_STATUS",
                "299, HTTP_UNEXPECTED_STATUS",
                "300, HTTP_UNEXPECTED_STATUS",
                "302, HTTP_UNEXPECTED_STATUS",
                "399, HTTP_UNEXPECTED_STATUS",
                "400, HTTP_CLIENT_ERROR",
                "401, HTTP_AUTH_ERROR",
                "403, HTTP_AUTH_ERROR",
                "404, HTTP_CLIENT_ERROR",
                "407, HTTP_CLIENT_ERROR",
                "408, HTTP_REQUEST_TIMEOUT",
                "409, HTTP_CLIENT_ERROR",
                "428, HTTP_CLIENT_ERROR",
                "429, HTTP_RATE_LIMITED",
                "430, HTTP_CLIENT_ERROR",
                "499, HTTP_CLIENT_ERROR",
                "500, HTTP_SERVER_ERROR",
                "502, HTTP_SERVER_ERROR",
                "503, HTTP_SERVER_ERROR",
                "504, HTTP_SERVER_ERROR",
                "599, HTTP_SERVER_ERROR"}
        )
        void HTTP_상태_코드에_따라_오류를_분류한다(int statusCode, CollectionErrorCode expected) {
            CollectionResponseException exception = createResponseException(FailureType.HTTP_ERROR, statusCode, null);

            assertEquals(expected, classifier.classify(exception));
        }
    }

    // ==================================================
    // 제공기관 응답 오류 분류
    // ==================================================

    @Nested
    class ProviderErrorTest {

        @Test
        void 제공기관_실패_응답을_분류한다() {
            CollectionResponseException exception = createResponseException(
                    FailureType.PROVIDER_ERROR,
                    200,
                    new IllegalStateException("Provider error")
            );

            assertEquals(PROVIDER_ERROR, classifier.classify(exception));
        }
    }

    // ==================================================
    // JSON 및 응답 구조 오류 분류
    // ==================================================

    @Nested
    class InvalidResponseTest {

        @Test
        void 실제_KMI_파싱_오류를_JSON_PARSE_ERROR로_분류한다() {
            LocalDate date = LocalDate.of(2026, 11, 1);
            RawApiResponse rawResponse = createRawResponse("{\"data\": [");
            KmiApiClient apiClient = mock(KmiApiClient.class);
            when(apiClient.fetchPrices("KDFSH08", KmiApiOperation.PRODUCTION_PRICE, date, date))
                    .thenReturn(rawResponse);
            KmiCollector collector = new KmiCollector(apiClient, new KmiResponseParser(jsonMapper));
            CollectionRequestCommand request = new CollectionRequestCommand(
                    UUID.randomUUID(), UUID.randomUUID(), Dataset.KMI, 1L, date, date,
                    Map.of("speciesCode", "KDFSH08", "operation", "PRODUCTION_PRICE")
            );

            CollectionResponseException exception = assertThrows(
                    CollectionResponseException.class,
                    () -> collector.collect(request)
            );

            assertAll(
                    () -> assertEquals(FailureType.INVALID_RESPONSE, exception.failureType()),
                    () -> assertSame(rawResponse, exception.rawApiResponse()),
                    () -> assertEquals(JSON_PARSE_ERROR, classifier.classify(exception)),
                    () -> assertTrue(classifier.classify(exception).isRetryable())
            );
        }

        @Test
        void 실제_aT_응답_구조_오류를_INVALID_RESPONSE로_분류한다() {
            LocalDate date = LocalDate.of(2026, 11, 1);
            RawApiResponse rawResponse = createRawResponse("{\"response\":{}}");
            AtApiClient apiClient = mock(AtApiClient.class);
            when(apiClient.fetchTrades(date, "MARKET", "LARGE", "MIDDLE", 1))
                    .thenReturn(rawResponse);
            AtCollector collector = new AtCollector(apiClient, new AtResponseParser(jsonMapper));
            CollectionRequestCommand request = new CollectionRequestCommand(
                    UUID.randomUUID(), UUID.randomUUID(), Dataset.AT, 1L, date, date,
                    Map.of(
                            "marketCode", "MARKET",
                            "largeCategoryCode", "LARGE",
                            "middleCategoryCode", "MIDDLE",
                            "pageNo", 1
                    )
            );

            CollectionResponseException exception = assertThrows(
                    CollectionResponseException.class,
                    () -> collector.collect(request)
            );

            assertAll(
                    () -> assertEquals(FailureType.INVALID_RESPONSE, exception.failureType()),
                    () -> assertSame(rawResponse, exception.rawApiResponse()),
                    () -> assertEquals(INVALID_RESPONSE, classifier.classify(exception)),
                    () -> assertFalse(classifier.classify(exception).isRetryable())
            );
        }

        @ParameterizedTest
        @ValueSource(strings = {"{\"data\": ]}", "{\"data\": ["})
        void JSON_구문_오류와_잘린_응답을_분류한다(String invalidJson) {
            StreamReadException parsingException = assertThrows(StreamReadException.class,
                    () -> jsonMapper.readTree(invalidJson));

            CollectionResponseException exception = createResponseException(FailureType.INVALID_RESPONSE,
                    200,
                    new IllegalStateException("JSON parsing failed", parsingException)
            );

            assertEquals(JSON_PARSE_ERROR, classifier.classify(exception));
        }

        @Test
        void JSON_타입_변환_오류는_재시도_대상에서_제외한다() {
            InputCoercionException coercionException;

            try (JsonParser parser = jsonMapper.createParser("2147483648")) {

                parser.nextToken();

                coercionException = assertThrows(InputCoercionException.class, parser::getIntValue);
            }

            CollectionResponseException exception = createResponseException(FailureType.INVALID_RESPONSE, 200, new IllegalStateException("JSON coercion failed", coercionException));

            assertEquals(INVALID_RESPONSE, classifier.classify(exception));
        }

        @Test
        void 중첩된_입력_변환_오류는_INVALID_RESPONSE로_분류한다() {
            InputCoercionException coercionException;

            try (JsonParser parser = jsonMapper.createParser("2147483648")) {
                parser.nextToken();
                coercionException = assertThrows(InputCoercionException.class, parser::getIntValue);
            }

            Throwable wrapped = new IllegalStateException(
                    "First wrapper",
                    new RuntimeException("Second wrapper", coercionException)
            );
            CollectionResponseException exception = createResponseException(
                    FailureType.INVALID_RESPONSE, 200, wrapped
            );

            assertEquals(INVALID_RESPONSE, classifier.classify(exception));
        }

        @Test
        void 응답_구조_오류는_INVALID_RESPONSE로_분류한다() {
            CollectionResponseException exception = createResponseException(FailureType.INVALID_RESPONSE, 200, new IllegalStateException("Missing response data"));

            assertEquals(INVALID_RESPONSE, classifier.classify(exception));
        }

        @Test
        void 원인_예외가_없어도_응답_오류를_분류한다() {
            CollectionResponseException exception = createResponseException(FailureType.INVALID_RESPONSE, 200, null);

            assertEquals(INVALID_RESPONSE, classifier.classify(exception));
        }

        @Test
        void 여러_단계로_래핑된_JSON_오류를_탐색한다() {
            StreamReadException parsingException = assertThrows(StreamReadException.class, () -> jsonMapper.readTree("{"));

            Throwable wrapped = new IllegalStateException("First wrapper", new RuntimeException("Second wrapper", parsingException));

            CollectionResponseException exception = createResponseException(FailureType.INVALID_RESPONSE, 200, wrapped);

            assertEquals(JSON_PARSE_ERROR, classifier.classify(exception));
        }

        @Test
        void 순환_참조가_있는_응답_예외도_탐색을_종료한다() {
            RuntimeException first = new RuntimeException("First");

            RuntimeException second = new RuntimeException("Second");

            first.initCause(second);
            second.initCause(first);

            CollectionResponseException exception = createResponseException(FailureType.INVALID_RESPONSE, 200, first);

            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertEquals(INVALID_RESPONSE, classifier.classify(exception)));
        }
    }

    // ==================================================
    // 네트워크 오류 분류
    // ==================================================

    @Nested
    class NetworkErrorTest {

        static Stream<Arguments> networkErrorCases() {
            return Stream.of(
                    Arguments.of(new SocketTimeoutException(), NETWORK_TIMEOUT),
                    Arguments.of(new HttpTimeoutException("Timeout"), NETWORK_TIMEOUT),
                    Arguments.of(new ConnectException(), NETWORK_ERROR),
                    Arguments.of(new NoRouteToHostException(), NETWORK_ERROR),
                    Arguments.of(new SocketException(), NETWORK_ERROR),
                    Arguments.of(new BindException(), TRANSPORT_ERROR),
                    Arguments.of(new SSLException("TLS error"), TRANSPORT_ERROR),
                    Arguments.of(new UnknownHostException(), TRANSPORT_ERROR),
                    Arguments.of(new IOException(), TRANSPORT_ERROR)
            );
        }

        @ParameterizedTest
        @MethodSource("networkErrorCases")
        void 네트워크_원인_예외에_따라_오류를_분류한다(IOException cause, CollectionErrorCode expected) {
            ResourceAccessException exception = createNetworkException(cause);

            assertEquals(expected, classifier.classify(exception));
        }

        @Test
        void 원인_예외가_없으면_TRANSPORT_ERROR로_분류한다() {
            ResourceAccessException exception = new ResourceAccessException("Unknown error");

            assertEquals(TRANSPORT_ERROR, classifier.classify(exception));
        }

        @Test
        void 중첩된_네트워크_타임아웃을_탐색한다() {
            IOException cause = new IOException("First wrapper",
                    new IOException("Second wrapper",
                            new SocketTimeoutException())
            );

            assertEquals(NETWORK_TIMEOUT, classifier.classify(createNetworkException(cause)));
        }

        @Test
        void 소켓_오류보다_내부_타임아웃을_우선한다() {
            SocketException socketException = new SocketException();

            socketException.initCause(new SocketTimeoutException());

            assertEquals(NETWORK_TIMEOUT, classifier.classify(createNetworkException(socketException)));
        }

        @Test
        void 기존_타임아웃을_소켓_오류가_덮어쓰지_않는다() {
            SocketTimeoutException timeoutException = new SocketTimeoutException();

            timeoutException.initCause(new SocketException());

            assertEquals(NETWORK_TIMEOUT, classifier.classify(createNetworkException(timeoutException)));
        }

        @Test
        void 소켓_오류보다_SSL_오류를_우선한다() {
            SocketException socketException = new SocketException();

            socketException.initCause(new SSLException("TLS error"));

            assertEquals(TRANSPORT_ERROR, classifier.classify(createNetworkException(socketException)));
        }

        @Test
        void 타임아웃보다_SSL_오류를_우선한다() {
            SocketTimeoutException timeoutException = new SocketTimeoutException();

            timeoutException.initCause(new SSLException("TLS error"));

            assertEquals(TRANSPORT_ERROR, classifier.classify(createNetworkException(timeoutException)));
        }

        @Test
        void 타임아웃보다_Bind_오류를_우선한다() {
            SocketTimeoutException timeoutException = new SocketTimeoutException();

            timeoutException.initCause(new BindException());

            assertEquals(TRANSPORT_ERROR, classifier.classify(createNetworkException(timeoutException)));
        }

        @Test
        void 소켓_오류보다_UnknownHost_오류를_우선한다() {
            SocketException socketException = new SocketException();

            socketException.initCause(new UnknownHostException());

            assertEquals(TRANSPORT_ERROR, classifier.classify(createNetworkException(socketException)));
        }

        @Test
        void 중첩된_호스트_확인_오류는_타임아웃보다_우선한다() {
            SocketTimeoutException timeoutException = new SocketTimeoutException();
            timeoutException.initCause(new IOException("Wrapper", new UnknownHostException()));

            assertEquals(TRANSPORT_ERROR, classifier.classify(createNetworkException(timeoutException)));
        }

        @Test
        void 순환_참조가_있는_네트워크_예외도_탐색을_종료한다() {
            IOException first = new IOException("First");
            IOException second = new IOException("Second");

            first.initCause(second);
            second.initCause(first);

            ResourceAccessException exception = createNetworkException(first);

            assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> assertEquals(TRANSPORT_ERROR, classifier.classify(exception)));
        }

        @Test
        void 동일한_예외를_반복_분류해도_결과가_일정하다() {
            ResourceAccessException exception = createNetworkException(new SocketTimeoutException());

            assertAll(() -> assertEquals(NETWORK_TIMEOUT, classifier.classify(exception)), () -> assertEquals(NETWORK_TIMEOUT, classifier.classify(exception)));
        }
    }
}
