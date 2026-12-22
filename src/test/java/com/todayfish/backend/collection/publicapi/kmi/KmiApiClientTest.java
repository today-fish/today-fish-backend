package com.todayfish.backend.collection.publicapi.kmi;

import com.sun.net.httpserver.HttpServer;
import com.todayfish.backend.collection.publicapi.model.RawApiResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class KmiApiClientTest {

    private static final String SPECIES_CODE = "KDFSH08";
    private static final LocalDate START_DATE = LocalDate.of(2026, 11, 1);
    private static final LocalDate END_DATE = LocalDate.of(2026, 11, 2);
    private static final int MAX_RESPONSE_BYTES = 10 * 1024 * 1024;

    private HttpServer server;
    private KmiApiClient client;

    private final List<String> receivedQueries = new CopyOnWriteArrayList<>();

    private volatile byte[] responseBody = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
    private volatile int responseStatus = 200;
    private volatile String responseContentType = "application/json";
    private volatile String responseRetryAfter;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        server.createContext("/API/openAPI.do", exchange -> {
            receivedQueries.add(exchange.getRequestURI().getRawQuery());

            if (responseContentType != null) {
                exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, responseContentType);
            }

            if (responseRetryAfter != null) {
                exchange.getResponseHeaders().set(HttpHeaders.RETRY_AFTER, responseRetryAfter);
            }

            exchange.sendResponseHeaders(responseStatus, responseBody.length);

            try (var output = exchange.getResponseBody()) {
                output.write(responseBody);
            }
        });

        server.start();

        URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/API/openAPI.do");
        KmiApiProperties properties = new KmiApiProperties(
                endpoint,
                "test-key",
                Duration.ofSeconds(2),
                Duration.ofSeconds(5)
        );
        client = new KmiApiClient(RestClient.builder(), properties);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void 기간과_작업을_요청하고_인증키는_원본_조건에서_제외한다() {
        // when
        RawApiResponse response = fetchPrices(LocalDate.of(2026, 11, 20));

        // then
        assertEquals(1, receivedQueries.size());

        Map<String, String> parameters = parseQuery(receivedQueries.getFirst());

        assertAll(
                () -> assertEquals("test-key", parameters.get("key")),
                () -> assertEquals(SPECIES_CODE, parameters.get("kdfshCode")),
                () -> assertEquals("prdlcPrice", parameters.get("subAction")),
                () -> assertEquals("20261101", parameters.get("startDt")),
                () -> assertEquals("20261120", parameters.get("endDt")),
                () -> assertFalse(response.requestParameters().containsKey("key")),
                () -> assertEquals(200, response.statusCode())
        );
    }

    @Test
    void HTTP_오류_응답의_상태와_본문을_원본으로_반환한다() {
        // given
        responseStatus = 503;
        responseContentType = "text/plain";
        responseBody = bytes("KMI unavailable");

        // when
        RawApiResponse response = fetchPrices(END_DATE);

        // then
        assertAll(
                () -> assertEquals(503, response.statusCode()),
                () -> assertArrayEquals(responseBody, response.body()),
                () -> assertEquals("text/plain", response.contentType())
        );
    }

    @Test
    void 응답_크기가_정확히_10MiB이면_허용한다() {
        // given
        responseBody = new byte[MAX_RESPONSE_BYTES];
        responseContentType = null;

        // when
        RawApiResponse response = fetchPrices(END_DATE);

        // then
        assertEquals(MAX_RESPONSE_BYTES, response.body().length);
    }

    @Test
    void 응답이_10MiB를_넘으면_외부_응답_오류로_처리한다() {
        // given
        responseBody = new byte[MAX_RESPONSE_BYTES + 1];
        responseContentType = null;

        // then
        assertThrows(IllegalStateException.class, () -> fetchPrices(END_DATE));
    }

    @Test
    void 잘못된_요청값은_HTTP_호출_전에_거부한다() {
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> client.fetchPrices(" ", KmiApiOperation.PRODUCTION_PRICE, START_DATE, END_DATE)),
                () -> assertThrows(NullPointerException.class, () -> client.fetchPrices(SPECIES_CODE, null, START_DATE, END_DATE)),
                () -> assertThrows(NullPointerException.class, () -> client.fetchPrices(SPECIES_CODE, KmiApiOperation.PRODUCTION_PRICE, null, END_DATE)),
                () -> assertThrows(NullPointerException.class, () -> client.fetchPrices(SPECIES_CODE, KmiApiOperation.PRODUCTION_PRICE, START_DATE, null)),
                () -> assertThrows(IllegalArgumentException.class, () -> client.fetchPrices(SPECIES_CODE, KmiApiOperation.PRODUCTION_PRICE, END_DATE, START_DATE))
        );

        assertTrue(receivedQueries.isEmpty());
    }

    @Test
    void 도매와_소매_작업의_subAction을_전송한다() {
        // given
        responseContentType = null;

        // when
        client.fetchPrices(SPECIES_CODE, KmiApiOperation.WHOLESALE_PRICE, START_DATE, START_DATE);
        client.fetchPrices(SPECIES_CODE, KmiApiOperation.RETAIL_PRICE, START_DATE, START_DATE);

        // then
        assertEquals(2, receivedQueries.size());

        Map<String, String> wholesaleQuery = parseQuery(receivedQueries.get(0));
        Map<String, String> retailQuery = parseQuery(receivedQueries.get(1));

        assertAll(
                () -> assertEquals("whsalPrice", wholesaleQuery.get("subAction")),
                () -> assertEquals("rtlsalPrice", retailQuery.get("subAction"))
        );
    }

    @ParameterizedTest
    @CsvSource(value = {
            "429|120",
            "503|Fri, 18 Dec 2026 13:00:00 GMT",
            "429|NULL",
            "200|NULL"
    },
            delimiter = '|',
            nullValues = "NULL"
    )
    void HTTP_응답의_RetryAfter를_원본_그대로_보존한다(int statusCode, String retryAfter) {
        // given
        responseStatus = statusCode;
        responseRetryAfter = retryAfter;
        responseContentType = null;

        // when
        RawApiResponse response = fetchPrices(LocalDate.of(2026, 11, 20));

        // then
        assertAll(
                () -> assertEquals(statusCode, response.statusCode()),
                () -> assertEquals(retryAfter, response.retryAfter())
        );
    }

    private RawApiResponse fetchPrices(LocalDate endDate) {
        return client.fetchPrices(SPECIES_CODE, KmiApiOperation.PRODUCTION_PRICE, START_DATE, endDate);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        assertNotNull(rawQuery, "요청 쿼리가 없습니다.");
        Map<String, String> parameters = new HashMap<>();

        for (String entry : rawQuery.split("&")) {
            int separator = entry.indexOf('=');
            assertTrue(separator > 0, "잘못된 쿼리: " + entry);

            String key = URLDecoder.decode(entry.substring(0, separator), StandardCharsets.UTF_8);
            String value = URLDecoder.decode(entry.substring(separator + 1), StandardCharsets.UTF_8);

            assertNull(parameters.put(key, value), "중복 쿼리 파라미터: " + key);
        }
        return parameters;
    }
}