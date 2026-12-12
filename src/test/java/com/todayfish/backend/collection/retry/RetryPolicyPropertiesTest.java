package com.todayfish.backend.collection.retry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RetryPolicyPropertiesTest {

    private static final RetryPolicy V1 = new RetryPolicy(
            3,
            Duration.ofSeconds(30),
            Duration.ofMinutes(5),
            Duration.ofSeconds(60)
    );

    private static final RetryPolicy V2 = new RetryPolicy(
            5,
            Duration.ofSeconds(20),
            Duration.ofMinutes(3),
            Duration.ofSeconds(60)
    );

    private RetryPolicyProperties createProperties() {
        return new RetryPolicyProperties(
                Map.of(
                        "at-v1", V1,
                        "at-v2", V2
                )
        );
    }

    @Test
    void 서로_다른_버전의_정책을_독립적으로_조회한다() {
        RetryPolicyProperties properties = createProperties();
        RetryPolicy v1 = properties.getPolicy("at-v1");
        RetryPolicy v2 = properties.getPolicy("at-v2");

        assertAll(
                () -> assertEquals(V1, v1),
                () -> assertEquals(V2, v2)
        );
    }

    @Test
    void 등록되지_않은_정책을_조회할_수_없다() {
        RetryPolicyProperties properties = createProperties();

        assertThrows(IllegalArgumentException.class, () -> properties.getPolicy("Not-exist-policyKey"));
    }

    @Test
    void 정책_Map은_null일_수_없다() {
        assertThrows(NullPointerException.class, () -> new RetryPolicyProperties(null));
    }

    @Test
    void 정책_Map은_비어있을_수_없다() {
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicyProperties(Map.of()));
    }

    @Test
    void 정책_Key는_null일_수_없다() {
        Map<String, RetryPolicy> policies = new HashMap<>();
        policies.put(null, V1);

        assertThrows(IllegalArgumentException.class, () -> new RetryPolicyProperties(policies));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   "})
    void 정책_Key는_비어있을_수_없다(String key) {
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicyProperties(Map.of(key, V1)));
    }

    @Test
    void 정책_Key는_255자까지_허용한다() {
        String key = "K".repeat(255);
        RetryPolicyProperties properties = assertDoesNotThrow(() -> new RetryPolicyProperties(Map.of(key, V1)));
        RetryPolicy policy = properties.getPolicy(key);

        assertEquals(V1, policy);
    }

    @Test
    void 정책_Key는_255자를_초과할_수_없다() {
        String key = "K".repeat(256);
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicyProperties(Map.of(key, V1)));
    }

    @Test
    void 정책_Key가_256자이면_조회할_수_없다() {
        RetryPolicyProperties properties = createProperties();
        String key = "K".repeat(256);

        assertThrows(IllegalArgumentException.class, () -> properties.getPolicy(key));
    }

    @Test
    void 정책_Value는_null일_수_없다() {
        Map<String, RetryPolicy> policies = new HashMap<>();
        policies.put("at-v1", null);

        assertThrows(NullPointerException.class, () -> new RetryPolicyProperties(policies));
    }

    @Test
    void 원본_Map이_변경되어도_기존_정책을_유지한다() {
        Map<String, RetryPolicy> original = new HashMap<>();
        original.put("at-v1", V1);
        RetryPolicyProperties properties = new RetryPolicyProperties(original);

        original.put("at-v1", V2);

        assertEquals(V1, properties.getPolicy("at-v1"));
    }

    @Test
    void 반환된_정책_Map을_직접_변경할_수_없다() {
        Map<String, RetryPolicy> policies = createProperties().policies();

        assertThrows(UnsupportedOperationException.class, () -> policies.put("new Key", V1));
        assertThrows(UnsupportedOperationException.class, () -> policies.replace("at-v1", V2));
    }

    @Test
    void 반환된_Map_수정_시도_후에도_기존_정책을_유지한다() {
        RetryPolicyProperties properties = createProperties();
        Map<String, RetryPolicy> policies = properties.policies();

        assertThrows(UnsupportedOperationException.class, () -> policies.put("at-v1", V2));

        assertAll(
                () -> assertEquals(V1, properties.getPolicy("at-v1")),
                () -> assertEquals(V2, properties.getPolicy("at-v2"))
        );
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "   "})
    void 잘못된_정책_Key로_조회할_수_없다(String key) {
        assertThrows(IllegalArgumentException.class, () -> createProperties().getPolicy(key));
    }
}
