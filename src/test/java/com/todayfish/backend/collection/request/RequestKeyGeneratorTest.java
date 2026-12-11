package com.todayfish.backend.collection.request;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RequestKeyGeneratorTest {

    private static final UUID JOB_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static final UUID OTHER_JOB_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void 동일한_요청_조건은_동일한_키를_생성한다() {
        Map<String, Object> params = Map.of("marketCode", "110001", "pageNo", 1);

        assertEquals(generate(JOB_ID, params), generate(JOB_ID, params));
    }

    @Test
    void 파라미터_순서가_달라도_동일한_키를_생성한다() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("marketCode", "110001");
        first.put("pageNo", 1);

        Map<String, Object> second = new LinkedHashMap<>();
        second.put("pageNo", 1);
        second.put("marketCode", "110001");

        assertEquals(generate(JOB_ID, first), generate(JOB_ID, second));
    }

    @Test
    void 파라미터_값이_다르면_다른_키를_생성한다() {
        assertNotEquals(generate(JOB_ID, Map.of("pageNo", 1)),
                generate(JOB_ID, Map.of("pageNo", 2)));
    }

    @Test
    void 상위_Job이_다르면_다른_키를_생성한다() {
        Map<String, Object> params = Map.of("pageNo", 1);
        assertNotEquals(generate(JOB_ID, params), generate(OTHER_JOB_ID, params));
    }

    @Test
    void 조회_일자가_다르면_다른_키를_생성한다() {
        assertNotEquals(generate(JOB_ID, Map.of("startDate", "2026-12-10")),
                generate(JOB_ID, Map.of("startDate", "2026-12-11")));
    }

    @Test
    void 같은_정수값은_숫자_타입이_달라도_동일한_키를_생성한다() {
        assertEquals(generate(JOB_ID, Map.of("pageNo", 1)),
                generate(JOB_ID, Map.of("pageNo", 1L)));
    }

    @Test
    void 문자열과_숫자는_서로_다른_키를_생성한다() {
        assertNotEquals(generate(JOB_ID, Map.of("pageNo", "1")),
                generate(JOB_ID, Map.of("pageNo", 1)));
    }

    @Test
    void 구분자가_포함된_값도_서로_구분한다() {
        assertNotEquals(generate(JOB_ID, Map.of("a", "b|c")),
                generate(JOB_ID, Map.of("a", "b", "c", "")));
    }

    @Test
    void RequestKey는_고정된_길이와_형식을_가진다() {
        String key = generate(JOB_ID, Map.of("pageNo", 1));

        assertEquals(112, key.length());

        assertTrue(key.matches("request\\|v1\\|" + JOB_ID + "\\|[0-9a-f]{64}"));
    }

    @Test
    void v1_키_생성_규칙을_유지한다() {
        String expected = "request|v1|" + JOB_ID + "|277450e2c82a9a4e5013a902bfa5fd26b" + "17079d52db16b5e6b7d570c891c13d5";

        assertEquals(expected, generate(JOB_ID, Map.of("marketCode", "110001", "pageNo", 1)));
    }

    private String generate(UUID jobId, Map<String, Object> params) {
        return RequestKeyGenerator.generateRequestKey(jobId, params);
    }
}