package com.todayfish.backend.collection.request;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.job.CollectionJob;
import com.todayfish.backend.collection.model.JobDefinition;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CollectionRequestTest {

    private static final Instant NOW = Instant.parse("2026-12-10T21:00:00Z");
    private static final Instant LEASE_UNTIL = NOW.plusSeconds(60);
    private static final UUID TOKEN = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID NEXT_TOKEN = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final Map<String, Object> PARAMS =
            Map.of(
                    "marketCode", "test-market",
                    "pageNo", 1
            );
    private CollectionJob job;
    private CollectionRequest request;

    @BeforeEach
    void setUp() {
        CollectionBatch batch = CollectionBatch.create(
                "batch-key",
                NOW
        );

        JobDefinition definition =
                JobDefinition.AT_PUBLIC_API;

        job = CollectionJob.create(
                batch,
                "job-key",
                definition.getCollectionType(),
                definition.getProvider(),
                definition.getDataset(),
                NOW
        );

        request = CollectionRequest.create(
                job,
                "request-key",
                PARAMS,
                "at-v1"
        );
    }

    private void claimRequest() {
        request.startExecution(TOKEN, NOW, LEASE_UNTIL);
    }

    private void assertLeaseCleared() {
        assertNull(request.getLeaseToken());
        assertNull(request.getLeaseUntil());
    }

    @Test
    void Request를_생성하면_PENDING_상태이다() {
        assertAll(
                () -> assertEquals(
                        RequestExecutionStatus.PENDING,
                        request.getStatus()
                ),
                () -> assertEquals(job, request.getJob()),
                () -> assertEquals(
                        "request-key",
                        request.getRequestKey()
                ),
                () -> assertEquals(
                        PARAMS,
                        request.getRequestParams()
                ),
                () -> assertEquals(
                        "at-v1",
                        request.getRetryPolicyKey()
                ),
                () -> assertEquals(0, request.getAttemptCount()),
                () -> assertNull(request.getNextAttemptAt()),
                () -> assertNull(request.getCompletedAt()),
                () -> assertNull(request.getErrorCode())
        );

        assertLeaseCleared();
    }

    @Test
    void 실행권을_획득하면_RUNNING_상태가_된다() {
        claimRequest();

        assertAll(
                () -> assertEquals(
                        RequestExecutionStatus.RUNNING,
                        request.getStatus()
                ),
                () -> assertEquals(1, request.getAttemptCount()),
                () -> assertEquals(TOKEN, request.getLeaseToken()),
                () -> assertEquals(
                        LEASE_UNTIL,
                        request.getLeaseUntil()
                ),
                () -> assertNull(request.getNextAttemptAt()),
                () -> assertNull(request.getCompletedAt())
        );
    }

    @Test
    void 실행중인_Request는_다시_점유할_수_없다() {
        claimRequest();

        assertThrows(
                IllegalStateException.class,
                () -> request.startExecution(
                        NEXT_TOKEN,
                        NOW,
                        LEASE_UNTIL
                )
        );

        assertEquals(1, request.getAttemptCount());
        assertEquals(TOKEN, request.getLeaseToken());
    }

    @Test
    void 만료시각이_유효하지_않으면_실행권을_획득할_수_없다() {
        assertThrows(
                IllegalArgumentException.class,
                () -> request.startExecution(TOKEN, NOW, NOW)
        );

        assertEquals(
                RequestExecutionStatus.PENDING,
                request.getStatus()
        );
        assertEquals(0, request.getAttemptCount());
        assertLeaseCleared();
    }

    @ParameterizedTest
    @EnumSource(
            value = RequestExecutionStatus.class,
            names = {"SUCCEEDED", "NO_DATA"}
    )
    void 정상_실행을_종료한다(RequestExecutionStatus result) {
        claimRequest();

        Instant completedAt = NOW.plusSeconds(10);

        request.complete(TOKEN, completedAt, result);

        assertAll(
                () -> assertEquals(result, request.getStatus()),
                () -> assertEquals(
                        completedAt,
                        request.getCompletedAt()
                ),
                () -> assertEquals(1, request.getAttemptCount()),
                () -> assertNull(request.getNextAttemptAt()),
                () -> assertNull(request.getErrorCode())
        );

        assertLeaseCleared();
    }

    @ParameterizedTest
    @EnumSource(
            value = RequestExecutionStatus.class,
            names = {"SUCCEEDED", "NO_DATA"},
            mode = EnumSource.Mode.EXCLUDE
    )
    void 정상_완료에_유효하지_않은_상태를_거부한다(
            RequestExecutionStatus result
    ) {
        claimRequest();

        assertThrows(
                IllegalArgumentException.class,
                () -> request.complete(
                        TOKEN,
                        NOW.plusSeconds(10),
                        result
                )
        );

        assertEquals(
                RequestExecutionStatus.RUNNING,
                request.getStatus()
        );
        assertEquals(TOKEN, request.getLeaseToken());
    }

    @Test
    void 일시적_실패를_재시도_상태로_전환한다() {
        claimRequest();

        Instant failedAt = NOW.plusSeconds(10);
        Instant retryAt = failedAt.plusSeconds(30);

        request.scheduleRetry(
                TOKEN,
                failedAt,
                retryAt,
                "NETWORK_ERROR"
        );

        assertAll(
                () -> assertEquals(
                        RequestExecutionStatus.RETRY_PENDING,
                        request.getStatus()
                ),
                () -> assertEquals(
                        retryAt,
                        request.getNextAttemptAt()
                ),
                () -> assertEquals(1, request.getAttemptCount()),
                () -> assertEquals(
                        "NETWORK_ERROR",
                        request.getErrorCode()
                ),
                () -> assertNull(request.getCompletedAt())
        );

        assertLeaseCleared();
    }

    @Test
    void 만료된_실행권을_회수한_뒤_새_토큰으로_다시_시작한다() {
        claimRequest();
        Instant expiredAt = LEASE_UNTIL;
        Instant retryAt = expiredAt.plusSeconds(30);

        assertTrue(request.recoverExpiredExecution(expiredAt, retryAt, "LEASE_EXPIRED"));
        assertEquals(RequestExecutionStatus.RETRY_PENDING, request.getStatus());
        assertLeaseCleared();

        request.startExecution(NEXT_TOKEN, retryAt, retryAt.plusSeconds(60));

        assertAll(
                () -> assertEquals(RequestExecutionStatus.RUNNING, request.getStatus()),
                () -> assertEquals(2, request.getAttemptCount()),
                () -> assertEquals(NEXT_TOKEN, request.getLeaseToken()),
                () -> assertNull(request.getNextAttemptAt())
        );
    }

    @Test
    void 잘못된_회수_시각은_기존_실행권을_유지한다() {
        claimRequest();

        assertThrows(IllegalArgumentException.class,
                () -> request.recoverExpiredExecution(LEASE_UNTIL, LEASE_UNTIL, "LEASE_EXPIRED"));

        assertAll(
                () -> assertEquals(RequestExecutionStatus.RUNNING, request.getStatus()),
                () -> assertEquals(TOKEN, request.getLeaseToken()),
                () -> assertEquals(LEASE_UNTIL, request.getLeaseUntil()),
                () -> assertEquals(1, request.getAttemptCount())
        );
    }

    @Test
    void 재시도_예정시각_이전에는_점유할_수_없다() {
        claimRequest();

        Instant retryAt = NOW.plusSeconds(40);

        request.scheduleRetry(
                TOKEN,
                NOW.plusSeconds(10),
                retryAt,
                "TIMEOUT"
        );

        assertThrows(
                IllegalStateException.class,
                () -> request.startExecution(
                        NEXT_TOKEN,
                        retryAt.minusSeconds(1),
                        retryAt.plusSeconds(60)
                )
        );

        assertEquals(1, request.getAttemptCount());
        assertEquals(
                RequestExecutionStatus.RETRY_PENDING,
                request.getStatus()
        );

        assertLeaseCleared();
    }

    @Test
    void 재시도_시각에_도달하면_새로운_실행권을_획득한다() {
        claimRequest();

        Instant retryAt = NOW.plusSeconds(40);
        Instant nextLeaseUntil = retryAt.plusSeconds(60);

        request.scheduleRetry(
                TOKEN,
                NOW.plusSeconds(10),
                retryAt,
                "TIMEOUT"
        );

        request.startExecution(
                NEXT_TOKEN,
                retryAt,
                nextLeaseUntil
        );

        assertAll(
                () -> assertEquals(
                        RequestExecutionStatus.RUNNING,
                        request.getStatus()
                ),
                () -> assertEquals(2, request.getAttemptCount()),
                () -> assertEquals(
                        NEXT_TOKEN,
                        request.getLeaseToken()
                ),
                () -> assertEquals(
                        nextLeaseUntil,
                        request.getLeaseUntil()
                ),
                () -> assertNull(request.getNextAttemptAt()),
                () -> assertEquals(
                        "TIMEOUT",
                        request.getErrorCode()
                )
        );
    }

    @Test
    void 다른_LeaseToken의_완료_요청을_거부한다() {
        claimRequest();

        assertThrows(
                IllegalStateException.class,
                () -> request.complete(
                        NEXT_TOKEN,
                        NOW.plusSeconds(10),
                        RequestExecutionStatus.SUCCEEDED
                )
        );

        assertEquals(
                RequestExecutionStatus.RUNNING,
                request.getStatus()
        );

        assertEquals(TOKEN, request.getLeaseToken());
        assertNull(request.getCompletedAt());
    }

    @Test
    void Lease_만료시각에_도달하면_완료를_거부한다() {
        claimRequest();

        assertThrows(
                IllegalStateException.class,
                () -> request.complete(
                        TOKEN,
                        LEASE_UNTIL,
                        RequestExecutionStatus.SUCCEEDED
                )
        );

        assertEquals(
                RequestExecutionStatus.RUNNING,
                request.getStatus()
        );
        assertNull(request.getCompletedAt());
    }

    @Test
    void 재점유_이후_이전_Token의_결과를_거부한다() {
        claimRequest();

        Instant retryAt = NOW.plusSeconds(40);

        request.scheduleRetry(
                TOKEN,
                NOW.plusSeconds(10),
                retryAt,
                "TIMEOUT"
        );

        request.startExecution(
                NEXT_TOKEN,
                retryAt,
                retryAt.plusSeconds(60)
        );

        assertThrows(
                IllegalStateException.class,
                () -> request.complete(
                        TOKEN,
                        retryAt.plusSeconds(1),
                        RequestExecutionStatus.SUCCEEDED
                )
        );

        assertEquals(NEXT_TOKEN, request.getLeaseToken());
        assertEquals(
                RequestExecutionStatus.RUNNING,
                request.getStatus()
        );
    }

    @Test
    void 영구적_실패를_종료_상태로_기록한다() {
        claimRequest();

        Instant failedAt = NOW.plusSeconds(10);

        request.failPermanently(
                TOKEN,
                failedAt,
                "UNAUTHORIZED"
        );

        assertAll(
                () -> assertEquals(
                        RequestExecutionStatus.FAILED_PERMANENT,
                        request.getStatus()
                ),
                () -> assertEquals(
                        failedAt,
                        request.getCompletedAt()
                ),
                () -> assertEquals(
                        "UNAUTHORIZED",
                        request.getErrorCode()
                ),
                () -> assertEquals(1, request.getAttemptCount()),
                () -> assertNull(request.getNextAttemptAt())
        );

        assertLeaseCleared();
    }

    @Test
    void 실행하지_않은_Request를_정책에_따라_제외한다() {
        request.excludeByPolicy(
                NOW,
                "OUT_OF_SCOPE"
        );

        assertAll(
                () -> assertEquals(
                        RequestExecutionStatus.EXCLUDED_BY_POLICY,
                        request.getStatus()
                ),
                () -> assertEquals(0, request.getAttemptCount()),
                () -> assertEquals(NOW, request.getCompletedAt()),
                () -> assertEquals(
                        "OUT_OF_SCOPE",
                        request.getErrorCode()
                )
        );

        assertLeaseCleared();
    }

    @Test
    void 생성_이후_외부_Map의_변경은_반영되지_않는다() {
        Map<String, Object> params = new HashMap<>(PARAMS);

        CollectionRequest created = CollectionRequest.create(
                job,
                "request-key",
                params,
                "at-v1"
        );

        params.put("pageNo", 2);

        assertEquals(
                1,
                created.getRequestParams().get("pageNo")
        );
    }

    @Test
    void 반환된_요청_파라미터를_직접_변경할_수_없다() {
        assertThrows(
                UnsupportedOperationException.class,
                () -> request.getRequestParams().put("pageNo", 2)
        );
    }
}
