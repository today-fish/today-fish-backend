package com.todayfish.backend.collection.request;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.batch.CollectionBatchRepository;
import com.todayfish.backend.collection.job.CollectionJob;
import com.todayfish.backend.collection.job.CollectionJobRepository;
import com.todayfish.backend.collection.model.JobDefinition;
import com.todayfish.backend.config.TestcontainersConfig;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class CollectionRequestRepositoryTest {

    @Autowired
    private CollectionBatchRepository batchRepository;
    @Autowired
    private CollectionJobRepository jobRepository;
    @Autowired
    private CollectionRequestRepository repository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-12-10T21:00:00Z");
    private static final Instant LEASE_UNTIL = NOW.plusSeconds(60);
    private static final Instant COMPLETED_AT = NOW.plusSeconds(10);
    private static final String POLICY_KEY = "at-v1";
    private CollectionJob job;

    @BeforeEach
    void setUp() {
        job = createRunningJob();
    }

    // ========================================
    // 테스트 데이터 생성
    // ========================================

    private CollectionJob createRunningJob() {
        CollectionBatch batch = CollectionBatch.create("batch-test-" + UUID.randomUUID(), NOW);

        batch.start(NOW, List.of("target-key"));
        batchRepository.saveAndFlush(batch);

        JobDefinition definition = JobDefinition.AT_PUBLIC_API;

        CollectionJob job = CollectionJob.create(
                batch,
                "job-test-" + UUID.randomUUID(),
                definition.getCollectionType(),
                definition.getProvider(),
                definition.getDataset(),
                NOW
        );

        job.start(NOW);

        return jobRepository.saveAndFlush(job);
    }

    private Map<String, Object> createParameters(int pageNo) {
        return Map.of(
                "marketCode", "110001",
                "largeCategoryCode", "06",
                "middleCategoryCode", "01",
                "startDate", "2026-12-10",
                "endDate", "2026-12-10",
                "pageNo", pageNo
        );
    }

    private CollectionRequest createRequest(CollectionJob job, int pageNo) {
        return createRequest(job, createParameters(pageNo));
    }

    private CollectionRequest createRequest(CollectionJob job, Map<String, Object> params) {
        String requestKey = RequestKeyGenerator.generateRequestKey(job.getId(), params);
        CollectionRequest request = CollectionRequest.create(job, requestKey, params, POLICY_KEY);
        return repository.saveAndFlush(request);
    }

    private void scheduleRetry(CollectionRequest request, Instant retryAt) {
        UUID token = UUID.randomUUID();
        request.startExecution(token, NOW, LEASE_UNTIL);
        request.scheduleRetry(token, NOW.plusSeconds(1), retryAt, "TIMEOUT");
    }

    private void completeRequest(CollectionRequest request, RequestExecutionStatus status) {
        if (status == RequestExecutionStatus.EXCLUDED_BY_POLICY) {
            request.excludeByPolicy(COMPLETED_AT, "OUT_OF_SCOPE");
            return;
        }

        UUID token = UUID.randomUUID();
        request.startExecution(token, NOW, LEASE_UNTIL);

        switch (status) {
            case SUCCEEDED, NO_DATA -> request.complete(token, COMPLETED_AT, status);
            case FAILED_PERMANENT -> request.failPermanently(token, COMPLETED_AT, "PERMANENT_ERROR");
            default -> throw new IllegalArgumentException("Unsupported completion status: " + status);
        }
    }

    // ========================================
    // 1. 영속성 검증
    // ========================================

    @Test
    void Request를_저장하고_RequestKey로_조회한다() {
        // given
        CollectionRequest request = createRequest(job, 1);
        entityManager.clear();

        // when
        CollectionRequest actual = repository.findByRequestKey(request.getRequestKey()).orElseThrow();
        // then
        assertAll(() -> assertNotNull(request.getId()), () -> assertNotSame(request, actual), () -> assertEquals(request.getId(), actual.getId()), () -> assertEquals(job.getId(), actual.getJob().getId()), () -> assertEquals(request.getRequestKey(), actual.getRequestKey()), () -> assertEquals(request.getRequestParams(), actual.getRequestParams()), () -> assertEquals(POLICY_KEY, actual.getRetryPolicyKey()), () -> assertEquals(RequestExecutionStatus.PENDING, actual.getStatus()), () -> assertEquals(0, actual.getAttemptCount()), () -> assertNull(actual.getNextAttemptAt()), () -> assertNull(actual.getLeaseToken()), () -> assertNull(actual.getLeaseUntil()), () -> assertNull(actual.getCompletedAt()), () -> assertNull(actual.getErrorCode()));
    }

    @Test
    void 존재하지_않는_RequestKey는_빈_Optional을_반환한다() {
        assertTrue(repository.findByRequestKey("non-existent-request-key").isEmpty());
    }

    @Test
    void JSONB_저장_전후_RequestKey가_동일하다() {
        // given
        Map<String, Object> params = Map.of("pageNo", 1L,
                "speciesId", 10_000_000_000L,
                "marketCode", "110001",
                "enabled", true
        );
        CollectionRequest request = createRequest(job, params);
        String originalKey = request.getRequestKey();
        entityManager.clear();

        // when
        CollectionRequest actual = repository.findById(request.getId()).orElseThrow();
        String recalculatedKey = RequestKeyGenerator.generateRequestKey(
                actual.getJob().getId(),
                actual.getRequestParams()
        );

        // then
        assertAll(
                () -> assertEquals(originalKey, recalculatedKey),
                () -> assertEquals(1, actual.getRequestParams().get("pageNo")),
                () -> assertEquals(10_000_000_000L, actual.getRequestParams().get("speciesId")),
                () -> assertEquals(RequestParameters.immutableCopy(params), actual.getRequestParams())
        );
    }

    // ========================================
    // 2. 신규 등록 및 중복 등록 방지
    // ========================================

    @Test
    void RequestKey가_존재하지_않으면_신규_등록한다() {
        // given
        UUID id = UUID.randomUUID();
        Map<String, Object> params = createParameters(1);
        String requestKey = RequestKeyGenerator.generateRequestKey(job.getId(), params);

        // when
        int affectedRows = repository.insertIfAbsent(
                id,
                job.getId(),
                requestKey,
                JSON_MAPPER.writeValueAsString(params),
                POLICY_KEY
        );
        entityManager.clear();
        CollectionRequest actual = repository.findByRequestKey(requestKey).orElseThrow();

        // then
        assertAll(
                () -> assertEquals(1, affectedRows),
                () -> assertEquals(id, actual.getId()),
                () -> assertEquals(job.getId(), actual.getJob().getId()),
                () -> assertEquals(requestKey, actual.getRequestKey()),
                () -> assertEquals(params, actual.getRequestParams()),
                () -> assertEquals(POLICY_KEY, actual.getRetryPolicyKey()),
                () -> assertEquals(RequestExecutionStatus.PENDING, actual.getStatus()),
                () -> assertEquals(0, actual.getAttemptCount()),
                () -> assertNull(actual.getNextAttemptAt()),
                () -> assertNull(actual.getLeaseToken()),
                () -> assertNull(actual.getLeaseUntil()),
                () -> assertNull(actual.getCompletedAt()),
                () -> assertNull(actual.getErrorCode())
        );
    }

    @Test
    void 동일한_RequestKey로_등록하면_기존_요청_조건을_유지한다() {
        // given
        CollectionRequest original = createRequest(job, 1);
        UUID duplicateId = UUID.randomUUID();

        // when
        int affectedRows = repository.insertIfAbsent(
                duplicateId,
                job.getId(),
                original.getRequestKey(),
                JSON_MAPPER.writeValueAsString(createParameters(2)),
                "at-v2"
        );
        entityManager.clear();
        CollectionRequest actual = repository.findByRequestKey(original.getRequestKey()).orElseThrow();

        // then
        assertAll(
                () -> assertEquals(0, affectedRows),
                () -> assertEquals(original.getId(), actual.getId()),
                () -> assertEquals(original.getRequestParams(), actual.getRequestParams()),
                () -> assertEquals(POLICY_KEY, actual.getRetryPolicyKey()),
                () -> assertFalse(repository.existsById(duplicateId)),
                () -> assertEquals(1, repository.findAllByJobId(job.getId()).size())
        );
    }

    @Test
    void 재시도중인_Request를_중복_등록해도_기존_상태를_유지한다() {
        // given
        CollectionRequest original = createRequest(job, 1);
        Instant retryAt = NOW.plusSeconds(30);
        scheduleRetry(original, retryAt);
        entityManager.flush();
        UUID duplicateId = UUID.randomUUID();

        // when
        int affectedRows = repository.insertIfAbsent(
                duplicateId,
                job.getId(),
                original.getRequestKey(),
                JSON_MAPPER.writeValueAsString(original.getRequestParams()), "at-v2"
        );
        entityManager.clear();
        CollectionRequest actual = repository.findById(original.getId()).orElseThrow();

        // then
        assertAll(
                () -> assertEquals(0, affectedRows),
                () -> assertEquals(RequestExecutionStatus.RETRY_PENDING, actual.getStatus()),
                () -> assertEquals(1, actual.getAttemptCount()),
                () -> assertEquals(retryAt, actual.getNextAttemptAt()),
                () -> assertEquals("TIMEOUT", actual.getErrorCode()),
                () -> assertEquals(POLICY_KEY, actual.getRetryPolicyKey()),
                () -> assertNull(actual.getLeaseToken()),
                () -> assertNull(actual.getLeaseUntil()),
                () -> assertNull(actual.getCompletedAt()),
                () -> assertFalse(repository.existsById(duplicateId))
        );
    }

    @ParameterizedTest
    @EnumSource(value = RequestExecutionStatus.class,
            names = {"SUCCEEDED", "NO_DATA", "EXCLUDED_BY_POLICY", "FAILED_PERMANENT"}
    )
    void 종료된_Request를_중복_등록해도_기존_결과를_유지한다(RequestExecutionStatus status) {
        // given
        CollectionRequest original = createRequest(job, 1);
        completeRequest(original, status);
        entityManager.flush();
        int originalAttemptCount = original.getAttemptCount();
        String originalErrorCode = original.getErrorCode();
        UUID duplicateId = UUID.randomUUID();

        // when
        int affectedRows = repository.insertIfAbsent(
                duplicateId,
                job.getId(),
                original.getRequestKey(),
                JSON_MAPPER.writeValueAsString(original.getRequestParams()),
                "at-v2"
        );
        entityManager.clear();
        CollectionRequest actual = repository.findById(original.getId()).orElseThrow();
        // then
        assertAll(
                () -> assertEquals(0, affectedRows),
                () -> assertEquals(status, actual.getStatus()),
                () -> assertEquals(originalAttemptCount, actual.getAttemptCount()),
                () -> assertEquals(COMPLETED_AT, actual.getCompletedAt()),
                () -> assertEquals(originalErrorCode, actual.getErrorCode()),
                () -> assertEquals(POLICY_KEY, actual.getRetryPolicyKey()),
                () -> assertNull(actual.getNextAttemptAt()),
                () -> assertNull(actual.getLeaseToken()),
                () -> assertNull(actual.getLeaseUntil()),
                () -> assertFalse(repository.existsById(duplicateId))
        );
    }

    // ========================================
    // 3. Job 소속 조회
    // ========================================

    @Test
    void Job_ID로_해당_Job의_Request만_조회한다() {
        // given
        CollectionRequest first = createRequest(job, 1);
        CollectionRequest second = createRequest(job, 2);
        CollectionJob otherJob = createRunningJob();
        CollectionRequest other = createRequest(otherJob, 1);
        entityManager.clear();

        // when
        List<UUID> requestIds = repository.findAllByJobId(
                        job.getId())
                .stream()
                .map(CollectionRequest::getId)
                .toList();

        // then
        assertAll(
                () -> assertEquals(2, requestIds.size()),
                () -> assertTrue(requestIds.contains(first.getId())),
                () -> assertTrue(requestIds.contains(second.getId())),
                () -> assertFalse(requestIds.contains(other.getId()))
        );
    }

    @Test
    void Request가_없는_Job은_빈_목록을_반환한다() {
        assertTrue(repository.findAllByJobId(job.getId()).isEmpty());
    }

    // ========================================
    // 4. 비관적 잠금 조회
    // ========================================

    @Test
    void Request_ID와_Job_ID가_일치하면_잠금_조회한다() {
        // given
        CollectionRequest request = createRequest(job, 1);
        entityManager.clear();

        // when
        CollectionRequest actual = repository.findByIdForUpdate(request.getId(), job.getId()).orElseThrow();

        // then
        assertAll(
                () -> assertEquals(request.getId(), actual.getId()),
                () -> assertEquals(job.getId(), actual.getJob().getId())
        );
    }

    @Test
    void 다른_Job에_속한_Request는_잠금_조회할_수_없다() {
        // given
        CollectionRequest request = createRequest(job, 1);
        CollectionJob otherJob = createRunningJob();

        entityManager.clear();

        // when & then
        assertTrue(repository.findByIdForUpdate(request.getId(), otherJob.getId()).isEmpty());
    }

    @Test
    void 존재하지_않는_Request는_잠금_조회할_수_없다() {
        assertTrue(repository.findByIdForUpdate(UUID.randomUUID(), job.getId()).isEmpty());
    }

    // ========================================
    // 5. 실행 준비 대상 조회
    // ========================================

    @Test
    void 최초_실행_및_재시도_시각에_도달한_Request만_조회한다() {
        // given
        CollectionRequest pending = createRequest(job, 1);
        CollectionRequest retryReady = createRequest(job, 2);
        CollectionRequest retryWaiting = createRequest(job, 3);
        CollectionRequest running = createRequest(job, 4);
        CollectionRequest succeeded = createRequest(job, 5);
        CollectionRequest noData = createRequest(job, 6);
        CollectionRequest excluded = createRequest(job, 7);
        CollectionRequest failed = createRequest(job, 8);
        Instant currentTime = NOW.plusSeconds(10);
        scheduleRetry(retryReady, currentTime);
        scheduleRetry(retryWaiting, currentTime.plusSeconds(30));
        running.startExecution(UUID.randomUUID(), NOW, LEASE_UNTIL);
        completeRequest(succeeded, RequestExecutionStatus.SUCCEEDED);
        completeRequest(noData, RequestExecutionStatus.NO_DATA);
        completeRequest(excluded, RequestExecutionStatus.EXCLUDED_BY_POLICY);
        completeRequest(failed, RequestExecutionStatus.FAILED_PERMANENT);
        CollectionJob otherJob = createRunningJob();
        CollectionRequest other = createRequest(otherJob, 1);

        entityManager.flush();
        entityManager.clear();

        // when
        List<UUID> actual = repository.findReadyRequestIds(
                job.getId(),
                currentTime,
                PageRequest.of(0, 100)
        );

        // then
        assertAll(
                () -> assertEquals(2, actual.size()),
                () -> assertTrue(actual.contains(pending.getId())),
                () -> assertTrue(actual.contains(retryReady.getId())),
                () -> assertFalse(actual.contains(retryWaiting.getId())),
                () -> assertFalse(actual.contains(running.getId())),
                () -> assertFalse(actual.contains(succeeded.getId())),
                () -> assertFalse(actual.contains(noData.getId())),
                () -> assertFalse(actual.contains(excluded.getId())),
                () -> assertFalse(actual.contains(failed.getId())),
                () -> assertFalse(actual.contains(other.getId()))
        );
    }

    @Test
    void 실행_준비_대상이_없으면_빈_목록을_반환한다() {
        // given
        CollectionRequest request = createRequest(job, 1);
        Instant retryAt = NOW.plusSeconds(30);
        scheduleRetry(request, retryAt);
        entityManager.flush();
        entityManager.clear();

        // when
        List<UUID> actual = repository.findReadyRequestIds(job.getId(), retryAt.minusSeconds(1), PageRequest.of(0, 100));

        // then
        assertTrue(actual.isEmpty());
    }

    @Test
    void 실행_준비_대상의_조회_개수를_제한한다() {
        // given
        createRequest(job, 1);
        createRequest(job, 2);
        createRequest(job, 3);

        entityManager.clear();

        // when
        List<UUID> actual = repository.findReadyRequestIds(
                job.getId(),
                NOW,
                PageRequest.of(0, 2)
        );

        // then
        assertAll(
                () -> assertEquals(2, actual.size()),
                () -> assertEquals(2L, actual.stream().distinct().count())
        );
    }

    @Test
    void 만료된_실행권을_가진_Request만_회수_대상으로_조회한다() {
        CollectionRequest expired = createRequest(job, 1);
        CollectionRequest active = createRequest(job, 2);
        CollectionRequest pending = createRequest(job, 3);
        CollectionJob otherJob = createRunningJob();
        CollectionRequest other = createRequest(otherJob, 1);

        expired.startExecution(UUID.randomUUID(), NOW, LEASE_UNTIL);
        active.startExecution(UUID.randomUUID(), NOW, LEASE_UNTIL.plusSeconds(1));
        other.startExecution(UUID.randomUUID(), NOW, LEASE_UNTIL);
        entityManager.flush();
        entityManager.clear();

        List<UUID> actual = repository.findExpiredRequestIds(
                job.getId(), LEASE_UNTIL, PageRequest.of(0, 100));

        assertEquals(List.of(expired.getId()), actual);
        assertFalse(actual.contains(active.getId()));
        assertFalse(actual.contains(pending.getId()));
        assertFalse(actual.contains(other.getId()));
    }

    // ========================================
    // 6. DB 제약조건 검증
    // ========================================

    @Test
    void 존재하지_않는_Job을_참조하면_DB에서_거부한다() {
        // given
        UUID nonExistentJobId = UUID.randomUUID();
        Map<String, Object> params = createParameters(1);
        String requestKey = RequestKeyGenerator.generateRequestKey(nonExistentJobId, params);

        // when & then
        assertThrows(DataIntegrityViolationException.class,
                () -> repository.insertIfAbsent(UUID.randomUUID(), nonExistentJobId, requestKey, JSON_MAPPER.writeValueAsString(params), POLICY_KEY));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "status = 'INVALID_STATUS'",
            "attempt_count = -1",
            "status = 'RUNNING', attempt_count = 1",
            "status = 'RETRY_PENDING', attempt_count = 1",
            "status = 'SUCCEEDED', attempt_count = 1",
            "lease_until = CURRENT_TIMESTAMP"}
    )
    void 유효하지_않은_Request_상태는_DB에서_거부한다(String updateClause) {
        // given
        CollectionRequest request = createRequest(job, 1);

        // when & then
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update("""
                UPDATE collection_request
                SET %s
                WHERE id = ?
                """.formatted(updateClause), request.getId()));
    }
}
