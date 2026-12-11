package com.todayfish.backend.collection.request;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.batch.CollectionBatchRepository;
import com.todayfish.backend.collection.batch.CollectionBatchService;
import com.todayfish.backend.collection.job.CollectionJobService;
import com.todayfish.backend.collection.model.JobDefinition;
import com.todayfish.backend.config.TestcontainersConfig;
import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest
@ActiveProfiles("test")
@Import({TestcontainersConfig.class, CollectionBatchService.class, CollectionJobService.class, CollectionRequestService.class, CollectionRequestServiceIntegrationTest.TestClockConfig.class})
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Execution(ExecutionMode.SAME_THREAD)
class CollectionRequestServiceIntegrationTest {

    @Autowired
    private CollectionBatchRepository batchRepository;
    @Autowired
    private CollectionBatchService batchService;
    @Autowired
    private CollectionJobService jobService;
    @Autowired
    private CollectionRequestService requestService;
    @Autowired
    private CollectionRequestRepository requestRepository;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Clock clock;
    private TransactionTemplate transactionTemplate;
    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");
    private static final Duration LEASE_DURATION = Duration.ofSeconds(60);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(30);
    private static final String POLICY_KEY = "at-v1";
    private static final Map<String, Object> PARAMS = Map.of("marketCode", "110001", "pageNo", 1);
    private UUID batchId;
    private UUID jobId;

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClockConfig {

        @Bean
        Clock clock() {
            return mock(Clock.class);
        }
    }

    @BeforeEach
    void setUp() {
        setCurrentTime(NOW);
        transactionTemplate = new TransactionTemplate(transactionManager);
        transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactionTemplate.setTimeout(10);
        CollectionBatch batch = CollectionBatch.create(
                "batch-request-test-" + UUID.randomUUID(),
                NOW.minusSeconds(120)
        );
        batch.start(NOW.minusSeconds(60), List.of("target-key"));
        batchId = batchRepository.saveAndFlush(batch).getId();
        jobId = jobService.getOrCreate(batchId, JobDefinition.AT_PUBLIC_API);
    }

    @AfterEach
    void tearDown() {
        if (batchId == null) {
            return;
        }

        transactionTemplate.executeWithoutResult(status -> {
            jdbcTemplate.update("""
                    DELETE FROM collection_request
                    WHERE job_id IN (
                        SELECT id
                        FROM collection_job
                        WHERE batch_id = ?
                    )
                    """, batchId);

            jdbcTemplate.update("""
                    DELETE FROM collection_job
                    WHERE batch_id = ?
                    """, batchId);

            jdbcTemplate.update("""
                    DELETE FROM collection_batch
                    WHERE id = ?
                    """, batchId);
        });
    }

    // ========================================
    // 테스트 지원 메서드
    // ========================================

    private void setCurrentTime(Instant instant) {
        when(clock.instant()).thenReturn(instant);
    }

    private void startJob() {
        assertTrue(jobService.tryStart(batchId, jobId, NOW.minusSeconds(10)));
    }

    private UUID createRequest() {
        return requestService.getOrCreate(batchId, jobId, PARAMS, POLICY_KEY);
    }

    private CollectionRequest findRequest(UUID requestId) {
        return requestRepository.findById(requestId).orElseThrow();
    }

    private RequestExecutionLease startRequest(UUID requestId) {
        return requestService.tryStartExecution(batchId, jobId, requestId, LEASE_DURATION).orElseThrow();
    }

    // ========================================
    // 1. Request 등록 및 멱등성
    // ========================================

    @Test
    void PENDING_Job에_Request를_등록하고_중복_등록을_방지한다() {
        UUID firstId = createRequest();
        UUID secondId = createRequest();

        CollectionRequest request = findRequest(firstId);

        assertAll(() -> assertEquals(firstId, secondId),
                () -> assertEquals(1, requestRepository.findAllByJobId(jobId).size()),
                () -> assertEquals(PARAMS, request.getRequestParams()),
                () -> assertEquals(POLICY_KEY, request.getRetryPolicyKey()),
                () -> assertEquals(RequestExecutionStatus.PENDING, request.getStatus()),
                () -> assertEquals(0, request.getAttemptCount())
        );

        assertTrue(requestService.tryStartExecution(batchId, jobId, firstId, LEASE_DURATION).isEmpty());
    }

    @Test
    void 동일한_RequestKey에_다른_재시도_정책을_등록할_수_없다() {
        UUID requestId = createRequest();

        assertThrows(IllegalStateException.class, () -> requestService.getOrCreate(batchId, jobId, PARAMS, "at-v2"));

        CollectionRequest actual = findRequest(requestId);

        assertAll(() -> assertEquals(POLICY_KEY, actual.getRetryPolicyKey()),
                () -> assertEquals(1, requestRepository.findAllByJobId(jobId).size()));
    }

    @Test
    void 동시에_등록해도_하나의_Request만_생성한다() throws Exception {

        List<UUID> results = runConcurrently(this::createRequest);

        assertAll(() -> assertEquals(results.get(0), results.get(1)),
                () -> assertEquals(1, requestRepository.findAllByJobId(jobId).size())
        );
    }

    // ========================================
    // 2. 동시 실행권 획득
    // ========================================

    @Test
    void 두_Worker가_동시에_실행권을_요청하면_하나만_성공한다() throws Exception {

        startJob();

        UUID requestId = createRequest();

        List<Optional<RequestExecutionLease>> results = runConcurrently(() -> requestService.tryStartExecution(batchId, jobId, requestId, LEASE_DURATION));

        List<RequestExecutionLease> acquiredLeases = results.stream().flatMap(Optional::stream).toList();

        assertEquals(1, acquiredLeases.size());

        RequestExecutionLease lease = acquiredLeases.getFirst();

        CollectionRequest actual = findRequest(requestId);

        assertAll(() -> assertEquals(RequestExecutionStatus.RUNNING, actual.getStatus()),
                () -> assertEquals(1, actual.getAttemptCount()),
                () -> assertEquals(1, lease.attemptCount()),
                () -> assertEquals(lease.leaseToken(), actual.getLeaseToken()),
                () -> assertEquals(NOW.plus(LEASE_DURATION), actual.getLeaseUntil())
        );
    }

    // ========================================
    // 3. 트랜잭션 Rollback
    // ========================================

    @Test
    void Request_등록_트랜잭션이_Rollback되면_데이터가_남지_않는다() {
        transactionTemplate.executeWithoutResult(status -> {
            createRequest();
            entityManager.flush();

            assertEquals(1, requestRepository.findAllByJobId(jobId).size());

            status.setRollbackOnly();
        });

        assertTrue(requestRepository.findAllByJobId(jobId).isEmpty());
    }

    @Test
    void 실행권_획득_트랜잭션이_Rollback되면_PENDING을_유지한다() {
        startJob();

        UUID requestId = createRequest();

        transactionTemplate.executeWithoutResult(status -> {
            startRequest(requestId);

            entityManager.flush();

            assertEquals(RequestExecutionStatus.RUNNING, findRequest(requestId).getStatus());

            status.setRollbackOnly();
        });

        CollectionRequest actual = findRequest(requestId);

        assertAll(() -> assertEquals(RequestExecutionStatus.PENDING, actual.getStatus()),
                () -> assertEquals(0, actual.getAttemptCount()),
                () -> assertNull(actual.getLeaseToken()),
                () -> assertNull(actual.getLeaseUntil())
        );
    }

    @Test
    void 결과_저장_트랜잭션이_Rollback되면_실행권을_유지한다() {
        startJob();
        UUID requestId = createRequest();
        RequestExecutionLease lease = startRequest(requestId);
        setCurrentTime(NOW.plusSeconds(10));

        transactionTemplate.executeWithoutResult(status -> {
            requestService.complete(batchId, jobId, requestId, lease.leaseToken(),
                    RequestExecutionStatus.SUCCEEDED);
            entityManager.flush();
            status.setRollbackOnly();
        });

        CollectionRequest actual = findRequest(requestId);
        assertAll(
                () -> assertEquals(RequestExecutionStatus.RUNNING, actual.getStatus()),
                () -> assertEquals(lease.leaseToken(), actual.getLeaseToken()),
                () -> assertEquals(lease.leaseUntil(), actual.getLeaseUntil()),
                () -> assertEquals(1, actual.getAttemptCount()),
                () -> assertNull(actual.getCompletedAt())
        );
    }

    // ========================================
    // 4. 정상 결과 반영 및 Dirty Checking
    // ========================================

    @ParameterizedTest
    @EnumSource(value = RequestExecutionStatus.class, names = {"SUCCEEDED", "NO_DATA"})
    void Request의_완료_결과를_DB에_저장한다(RequestExecutionStatus result) {
        startJob();

        UUID requestId = createRequest();

        RequestExecutionLease lease = startRequest(requestId);

        Instant completedAt = NOW.plusSeconds(10);

        setCurrentTime(completedAt);

        requestService.complete(batchId, jobId, requestId, lease.leaseToken(), result);

        CollectionRequest actual = findRequest(requestId);

        assertAll(() -> assertEquals(result, actual.getStatus()),
                () -> assertEquals(completedAt, actual.getCompletedAt()),
                () -> assertEquals(1, actual.getAttemptCount()),
                () -> assertNull(actual.getLeaseToken()),
                () -> assertNull(actual.getLeaseUntil()),
                () -> assertNull(actual.getNextAttemptAt()),
                () -> assertNull(actual.getErrorCode())
        );
    }

    @Test
    void 최종_실패를_Request에_저장하고_Lease를_해제한다() {
        startJob();
        UUID requestId = createRequest();
        RequestExecutionLease lease = startRequest(requestId);
        Instant failedAt = NOW.plusSeconds(10);
        setCurrentTime(failedAt);

        requestService.failPermanently(batchId, jobId, requestId,
                lease.leaseToken(), "INVALID_RESPONSE");

        CollectionRequest actual = findRequest(requestId);
        assertAll(
                () -> assertEquals(RequestExecutionStatus.FAILED_PERMANENT, actual.getStatus()),
                () -> assertEquals("INVALID_RESPONSE", actual.getErrorCode()),
                () -> assertEquals(failedAt, actual.getCompletedAt()),
                () -> assertEquals(1, actual.getAttemptCount()),
                () -> assertNull(actual.getLeaseToken()),
                () -> assertNull(actual.getLeaseUntil()),
                () -> assertNull(actual.getNextAttemptAt())
        );
        assertTrue(requestService.tryStartExecution(batchId, jobId, requestId, LEASE_DURATION).isEmpty());
    }

    @Test
    void 정책_제외를_Request에_저장하고_실행하지_않는다() {
        startJob();
        UUID requestId = createRequest();
        Instant excludedAt = NOW.plusSeconds(10);
        setCurrentTime(excludedAt);

        requestService.excludeByPolicy(batchId, jobId, requestId, "OUT_OF_SCOPE");

        CollectionRequest actual = findRequest(requestId);
        assertAll(
                () -> assertEquals(RequestExecutionStatus.EXCLUDED_BY_POLICY, actual.getStatus()),
                () -> assertEquals("OUT_OF_SCOPE", actual.getErrorCode()),
                () -> assertEquals(excludedAt, actual.getCompletedAt()),
                () -> assertEquals(0, actual.getAttemptCount()),
                () -> assertNull(actual.getLeaseToken()),
                () -> assertNull(actual.getLeaseUntil())
        );
        assertTrue(requestService.tryStartExecution(batchId, jobId, requestId, LEASE_DURATION).isEmpty());
    }

    @Test
    void 다른_Job의_Request는_실행하거나_완료할_수_없다() {
        startJob();
        UUID otherJobId = jobService.getOrCreate(batchId, JobDefinition.KMI_PUBLIC_API);
        assertTrue(jobService.tryStart(batchId, otherJobId, NOW.minusSeconds(10)));
        UUID otherRequestId = requestService.getOrCreate(batchId, otherJobId, PARAMS, POLICY_KEY);

        assertTrue(requestService.tryStartExecution(batchId, jobId, otherRequestId,
                LEASE_DURATION).isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> requestService.complete(batchId, jobId, otherRequestId,
                        UUID.randomUUID(), RequestExecutionStatus.SUCCEEDED));

        CollectionRequest actual = findRequest(otherRequestId);
        assertAll(
                () -> assertEquals(RequestExecutionStatus.PENDING, actual.getStatus()),
                () -> assertEquals(0, actual.getAttemptCount()),
                () -> assertNull(actual.getLeaseToken()),
                () -> assertNull(actual.getCompletedAt())
        );
    }

    // ========================================
    // 5. 재시도 예약 및 재실행
    // ========================================

    @Test
    void 재시도_예정_시각에_도달하면_새로운_실행권을_획득한다() {
        startJob();
        UUID requestId = createRequest();
        RequestExecutionLease first = startRequest(requestId);
        Instant failedAt = NOW.plusSeconds(10);
        setCurrentTime(failedAt);
        requestService.scheduleRetry(batchId, jobId, requestId, first.leaseToken(), RETRY_DELAY, "TIMEOUT");
        Instant retryAt = failedAt.plus(RETRY_DELAY);
        CollectionRequest retryPending = findRequest(requestId);

        assertAll(() -> assertEquals(RequestExecutionStatus.RETRY_PENDING, retryPending.getStatus()),
                () -> assertEquals(retryAt, retryPending.getNextAttemptAt()),
                () -> assertEquals(1, retryPending.getAttemptCount()),
                () -> assertNull(retryPending.getLeaseToken()),
                () -> assertNull(retryPending.getLeaseUntil())
        );
        setCurrentTime(retryAt.minusSeconds(1));
        assertTrue(requestService.tryStartExecution(batchId, jobId, requestId, LEASE_DURATION).isEmpty());

        setCurrentTime(retryAt);
        RequestExecutionLease second = startRequest(requestId);
        assertAll(() -> assertEquals(2, second.attemptCount()),
                () -> assertNotEquals(first.leaseToken(), second.leaseToken())
        );

        // 이전 Worker의 지연된 응답 거부
        assertThrows(IllegalStateException.class,
                () -> requestService.complete(batchId, jobId, requestId, first.leaseToken(),
                        RequestExecutionStatus.SUCCEEDED)
        );

        CollectionRequest actual = findRequest(requestId);

        assertAll(() -> assertEquals(RequestExecutionStatus.RUNNING, actual.getStatus()),
                () -> assertEquals(2, actual.getAttemptCount()),
                () -> assertEquals(second.leaseToken(), actual.getLeaseToken()),
                () -> assertNull(actual.getNextAttemptAt())
        );
    }

    // ========================================
    // 6. 만료된 Lease 회수
    // ========================================

    @Test
    void 만료된_Lease만_회수하고_기존_실행권을_무효화한다() {
        startJob();
        UUID requestId = createRequest();
        RequestExecutionLease first = startRequest(requestId);
        Instant expiredAt = first.leaseUntil();
        setCurrentTime(expiredAt.minusSeconds(1));
        assertFalse(requestService.tryRecoverExpiredExecution(batchId, jobId, requestId, RETRY_DELAY, "LEASE_EXPIRED"));
        setCurrentTime(expiredAt);

        // 만료된 Lease의 결과 반영은 회수 전에도 거부한다.
        assertThrows(IllegalStateException.class,
                () -> requestService.complete(batchId, jobId, requestId, first.leaseToken(),
                        RequestExecutionStatus.SUCCEEDED));
        assertTrue(requestService.tryRecoverExpiredExecution(
                batchId,
                jobId,
                requestId,
                RETRY_DELAY,
                "LEASE_EXPIRED")
        );
        // 동일 Request를 중복 회수할 수 없다.
        assertFalse(requestService.tryRecoverExpiredExecution(
                batchId,
                jobId,
                requestId,
                RETRY_DELAY,
                "LEASE_EXPIRED")
        );

        CollectionRequest recovered = findRequest(requestId);
        Instant retryAt = expiredAt.plus(RETRY_DELAY);

        assertAll(() -> assertEquals(RequestExecutionStatus.RETRY_PENDING, recovered.getStatus()),
                () -> assertEquals(1, recovered.getAttemptCount()),
                () -> assertEquals(retryAt, recovered.getNextAttemptAt()),
                () -> assertEquals("LEASE_EXPIRED", recovered.getErrorCode()),
                () -> assertNull(recovered.getLeaseToken()),
                () -> assertNull(recovered.getLeaseUntil()),
                () -> assertNull(recovered.getCompletedAt())
        );

        setCurrentTime(retryAt);
        RequestExecutionLease second = startRequest(requestId);

        assertEquals(2, second.attemptCount());
        assertNotEquals(first.leaseToken(), second.leaseToken());

        assertThrows(IllegalStateException.class,
                () -> requestService.complete(batchId, jobId, requestId, first.leaseToken(),
                        RequestExecutionStatus.SUCCEEDED)
        );

        requestService.complete(batchId, jobId, requestId, second.leaseToken(), RequestExecutionStatus.SUCCEEDED);
        CollectionRequest actual = findRequest(requestId);

        assertAll(() -> assertEquals(RequestExecutionStatus.SUCCEEDED, actual.getStatus()),
                () -> assertEquals(2, actual.getAttemptCount()),
                () -> assertNull(actual.getLeaseToken())
        );
    }

    @Test
    void 만료된_Lease를_동시에_회수하면_하나만_성공한다() throws Exception {

        startJob();
        UUID requestId = createRequest();
        RequestExecutionLease lease = startRequest(requestId);
        setCurrentTime(lease.leaseUntil());
        List<Boolean> results = runConcurrently(() -> requestService.tryRecoverExpiredExecution(batchId, jobId, requestId, RETRY_DELAY, "LEASE_EXPIRED"));
        long successCount = results.stream().filter(Boolean.TRUE::equals).count();
        CollectionRequest actual = findRequest(requestId);

        assertAll(() -> assertEquals(1L, successCount),
                () -> assertEquals(RequestExecutionStatus.RETRY_PENDING, actual.getStatus()),
                () -> assertEquals(1, actual.getAttemptCount()),
                () -> assertNull(actual.getLeaseToken()),
                () -> assertEquals(lease.leaseUntil().plus(RETRY_DELAY), actual.getNextAttemptAt())
        );
    }

    @Test
    void 만료_회수_트랜잭션이_Rollback되면_기존_Lease를_유지한다() {
        startJob();
        UUID requestId = createRequest();
        RequestExecutionLease lease = startRequest(requestId);
        setCurrentTime(lease.leaseUntil());

        transactionTemplate.executeWithoutResult(status -> {
            assertTrue(requestService.tryRecoverExpiredExecution(batchId, jobId, requestId,
                    RETRY_DELAY, "LEASE_EXPIRED"));
            entityManager.flush();
            status.setRollbackOnly();
        });

        CollectionRequest actual = findRequest(requestId);
        assertAll(
                () -> assertEquals(RequestExecutionStatus.RUNNING, actual.getStatus()),
                () -> assertEquals(lease.leaseToken(), actual.getLeaseToken()),
                () -> assertEquals(lease.leaseUntil(), actual.getLeaseUntil()),
                () -> assertEquals(1, actual.getAttemptCount()),
                () -> assertNull(actual.getNextAttemptAt()),
                () -> assertNull(actual.getErrorCode())
        );
    }

    // ========================================
    // 7. 부모 Batch 취소
    // ========================================

    @Test
    void Batch_취소_이후_Request의_실행과_결과_반영을_거부한다() {
        startJob();
        UUID requestId = createRequest();
        RequestExecutionLease lease = startRequest(requestId);
        Instant canceledAt = NOW.plusSeconds(10);
        setCurrentTime(canceledAt);
        batchService.cancel(batchId, canceledAt);

        assertThrows(IllegalStateException.class,
                () -> requestService.tryStartExecution(batchId, jobId, requestId, LEASE_DURATION)
        );

        assertThrows(IllegalStateException.class,
                () -> requestService.complete(batchId, jobId, requestId, lease.leaseToken(),
                        RequestExecutionStatus.SUCCEEDED)
        );

        setCurrentTime(lease.leaseUntil());
        assertThrows(IllegalStateException.class, () -> requestService.tryRecoverExpiredExecution(batchId, jobId, requestId, RETRY_DELAY, "LEASE_EXPIRED"));

        CollectionRequest actual = findRequest(requestId);
        assertAll(() -> assertEquals(RequestExecutionStatus.RUNNING, actual.getStatus()),
                () -> assertEquals(1, actual.getAttemptCount()),
                () -> assertEquals(lease.leaseToken(), actual.getLeaseToken()),
                () -> assertNull(actual.getCompletedAt())
        );
    }

    // ========================================
    // 동시성 테스트 지원
    // ========================================

    private <T> List<T> runConcurrently(Supplier<T> operation) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        Callable<T> worker = () -> transactionTemplate.execute(status -> {
            awaitBarrier(barrier);
            return operation.get();
        });

        try {
            Future<T> first = executor.submit(worker);
            Future<T> second = executor.submit(worker);

            return List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();

            assertTrue(executor.awaitTermination(15, TimeUnit.SECONDS), "Concurrent test workers did not terminate");
        }
    }

    private void awaitBarrier(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Worker interrupted", e);
        } catch (BrokenBarrierException | TimeoutException e) {
            throw new IllegalStateException("Worker synchronization failed", e);
        }
    }
}
