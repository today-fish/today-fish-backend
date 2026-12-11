package com.todayfish.backend.collection.request;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.batch.CollectionBatchRepository;
import com.todayfish.backend.collection.job.CollectionJob;
import com.todayfish.backend.collection.job.CollectionJobRepository;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CollectionRequestServiceTest {

    @Mock
    private CollectionBatchRepository batchRepository;
    @Mock
    private CollectionJobRepository jobRepository;
    @Mock
    private CollectionRequestRepository requestRepository;
    @Mock
    private CollectionBatch batch;
    @Mock
    private CollectionJob job;
    private CollectionRequestService service;
    private CollectionRequest request;

    private static final UUID BATCH_ID = UUID.randomUUID();
    private static final UUID JOB_ID = UUID.randomUUID();
    private static final UUID REQUEST_ID = UUID.randomUUID();
    private static final UUID LEASE_TOKEN = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");
    private static final Duration LEASE_DURATION = Duration.ofSeconds(60);
    private static final String POLICY_KEY = "at-v1";
    private static final Map<String, Object> PARAMS = Map.of("marketCode", "110001", "pageNo", 1);
    private static final String REQUEST_KEY = RequestKeyGenerator.generateRequestKey(JOB_ID, PARAMS);
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new CollectionRequestService(batchRepository, jobRepository, requestRepository, JSON_MAPPER, clock);
        request = CollectionRequest.create(job, REQUEST_KEY, PARAMS, POLICY_KEY);
    }

    private void mockParents(CollectionExecutionStatus jobStatus) {
        when(batchRepository.findByIdForUpdate(BATCH_ID)).thenReturn(Optional.of(batch));
        when(batch.getStatus()).thenReturn(CollectionExecutionStatus.RUNNING);
        when(jobRepository.findByIdForUpdate(JOB_ID, BATCH_ID)).thenReturn(Optional.of(job));
        when(job.getStatus()).thenReturn(jobStatus);
    }

    private void mockRunningParents() {
        mockParents(CollectionExecutionStatus.RUNNING);
    }

    private void mockRequestLookup() {
        when(requestRepository.findByIdForUpdate(REQUEST_ID, JOB_ID)).thenReturn(Optional.of(request));
    }

    private void startRequest() {
        request.startExecution(LEASE_TOKEN, NOW.minusSeconds(10), NOW.plusSeconds(50));
    }

    private void prepareRetry(Instant nextAttemptAt) {
        startRequest();

        request.scheduleRetry(LEASE_TOKEN, NOW.minusSeconds(5), nextAttemptAt, "TIMEOUT");
    }

    // ========================================
    // 1. Request 등록
    // ========================================

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"PENDING", "RUNNING"})
    void 활성_Job에_Request를_신규_등록한다(CollectionExecutionStatus jobStatus) {
        // given
        mockParents(jobStatus);
        when(requestRepository.insertIfAbsent(any(UUID.class), eq(JOB_ID), eq(REQUEST_KEY), anyString(), eq(POLICY_KEY))).thenReturn(1);

        // when
        UUID result = service.getOrCreate(BATCH_ID, JOB_ID, PARAMS, POLICY_KEY);

        // then
        ArgumentCaptor<UUID> idCaptor = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(requestRepository).insertIfAbsent(
                idCaptor.capture(),
                eq(JOB_ID),
                eq(REQUEST_KEY),
                jsonCaptor.capture(),
                eq(POLICY_KEY)
        );
        Map<?, ?> actualParams = JSON_MAPPER.readValue(jsonCaptor.getValue(), Map.class);
        assertAll(
                () -> assertNotNull(result),
                () -> assertEquals(idCaptor.getValue(), result),
                () -> assertEquals(PARAMS, actualParams)
        );
        verify(requestRepository, never()).findByRequestKey(anyString());
    }

    @Test
    void 동일한_RequestKey가_존재하면_기존_ID를_반환한다() {
        // given
        mockRunningParents();

        CollectionRequest existing = mock(CollectionRequest.class);

        when(existing.getId()).thenReturn(REQUEST_ID);
        when(existing.getJob()).thenReturn(job);
        when(job.getId()).thenReturn(JOB_ID);
        when(existing.getRequestParams()).thenReturn(PARAMS);
        when(existing.getRetryPolicyKey()).thenReturn("at-v2");

        when(requestRepository.insertIfAbsent(any(UUID.class), eq(JOB_ID), eq(REQUEST_KEY), anyString(), eq("at-v2"))).thenReturn(0);
        when(requestRepository.findByRequestKey(REQUEST_KEY)).thenReturn(Optional.of(existing));

        // when
        UUID result = service.getOrCreate(BATCH_ID, JOB_ID, PARAMS, "at-v2");

        // then
        assertEquals(REQUEST_ID, result);
        verify(requestRepository).findByRequestKey(REQUEST_KEY);
    }

    @Test
    void 동일한_RequestKey의_요청_조건이_다르면_예외가_발생한다() {
        // given
        mockRunningParents();

        CollectionRequest existing = mock(CollectionRequest.class);

        when(existing.getJob()).thenReturn(job);
        when(job.getId()).thenReturn(JOB_ID);

        when(existing.getRequestParams()).thenReturn(Map.of("pageNo", 2));
        when(requestRepository.insertIfAbsent(any(UUID.class), eq(JOB_ID), eq(REQUEST_KEY), anyString(), eq(POLICY_KEY))).thenReturn(0);
        when(requestRepository.findByRequestKey(REQUEST_KEY)).thenReturn(Optional.of(existing));

        // when & then
        assertThrows(IllegalStateException.class, () -> service.getOrCreate(BATCH_ID, JOB_ID, PARAMS, POLICY_KEY));
    }

    @Test
    void 동일한_RequestKey의_재시도_정책이_다르면_거부한다() {
        mockRunningParents();

        CollectionRequest existing = mock(CollectionRequest.class);
        when(existing.getJob()).thenReturn(job);
        when(job.getId()).thenReturn(JOB_ID);
        when(existing.getRequestParams()).thenReturn(PARAMS);
        when(existing.getRetryPolicyKey()).thenReturn(POLICY_KEY);
        when(requestRepository.insertIfAbsent(any(UUID.class), eq(JOB_ID), eq(REQUEST_KEY), anyString(), eq("at-v2")))
                .thenReturn(0);
        when(requestRepository.findByRequestKey(REQUEST_KEY)).thenReturn(Optional.of(existing));

        assertThrows(IllegalStateException.class,
                () -> service.getOrCreate(BATCH_ID, JOB_ID, PARAMS, "at-v2"));
    }

    @Test
    void 중복_등록_이후_기존_Request가_없으면_예외가_발생한다() {
        // given
        mockRunningParents();

        when(requestRepository.insertIfAbsent(any(UUID.class), eq(JOB_ID), eq(REQUEST_KEY), anyString(), eq(POLICY_KEY))).thenReturn(0);
        when(requestRepository.findByRequestKey(REQUEST_KEY)).thenReturn(Optional.empty());

        // when & then
        assertThrows(IllegalStateException.class, () -> service.getOrCreate(BATCH_ID, JOB_ID, PARAMS, POLICY_KEY));
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"SUCCEEDED", "PARTIAL_SUCCESS", "FAILED", "CANCELED"})
    void 종료된_Job에는_Request를_등록할_수_없다(CollectionExecutionStatus jobStatus) {
        // given
        mockParents(jobStatus);

        // when & then
        assertThrows(IllegalStateException.class, () -> service.getOrCreate(BATCH_ID, JOB_ID, PARAMS, POLICY_KEY));
        verifyNoInteractions(requestRepository);
    }

    @Test
    void 유효하지_않은_RetryPolicyKey로_등록할_수_없다() {
        assertThrows(IllegalArgumentException.class, () -> service.getOrCreate(BATCH_ID, JOB_ID, PARAMS, " "));
        verifyNoInteractions(batchRepository, jobRepository, requestRepository);
    }

    // ========================================
    // 2. Request 실행권 획득
    // ========================================

    @Test
    void PENDING_Request의_실행권을_획득한다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        // when
        RequestExecutionLease lease = service.tryStartExecution(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_DURATION).orElseThrow();

        // then
        assertAll(() -> assertEquals(REQUEST_ID, lease.requestId()), () -> assertNotNull(lease.leaseToken()), () -> assertEquals(1, lease.attemptCount()), () -> assertEquals(NOW.plus(LEASE_DURATION), lease.leaseUntil()), () -> assertEquals(RequestExecutionStatus.RUNNING, request.getStatus()), () -> assertEquals(1, request.getAttemptCount()), () -> assertEquals(lease.leaseToken(), request.getLeaseToken()), () -> assertEquals(lease.leaseUntil(), request.getLeaseUntil()));
        InOrder order = inOrder(batchRepository, jobRepository, requestRepository);
        order.verify(batchRepository).findByIdForUpdate(BATCH_ID);
        order.verify(jobRepository).findByIdForUpdate(JOB_ID, BATCH_ID);
        order.verify(requestRepository).findByIdForUpdate(REQUEST_ID, JOB_ID);
        verify(requestRepository, never()).save(any());
    }

    @Test
    void 재시도_시각에_도달하면_새로운_실행권을_획득한다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        prepareRetry(NOW);

        // when
        RequestExecutionLease lease = service.tryStartExecution(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_DURATION)
                .orElseThrow();

        // then
        assertAll(() -> assertEquals(2, lease.attemptCount()),
                () -> assertNotEquals(LEASE_TOKEN, lease.leaseToken()),
                () -> assertEquals(RequestExecutionStatus.RUNNING, request.getStatus()),
                () -> assertEquals(2, request.getAttemptCount()),
                () -> assertNull(request.getNextAttemptAt()),
                () -> assertEquals(lease.leaseToken(), request.getLeaseToken())
        );
    }

    @Test
    void 재시도_시각이_도달하지_않으면_실행권을_획득하지_못한다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        Instant retryAt = NOW.plusSeconds(30);
        prepareRetry(retryAt);

        // when
        Optional<RequestExecutionLease> result = service.tryStartExecution(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_DURATION);

        // then
        assertAll(() -> assertTrue(result.isEmpty()),
                () -> assertEquals(1, request.getAttemptCount()),
                () -> assertEquals(RequestExecutionStatus.RETRY_PENDING, request.getStatus()),
                () -> assertEquals(retryAt, request.getNextAttemptAt()),
                () -> assertNull(request.getLeaseToken())
        );
    }

    @Test
    void 실행중인_Request의_실행권을_다시_획득할_수_없다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        startRequest();

        // when
        Optional<RequestExecutionLease> result = service.tryStartExecution(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_DURATION);

        // then
        assertAll(() -> assertTrue(result.isEmpty()),
                () -> assertEquals(1, request.getAttemptCount()),
                () -> assertEquals(LEASE_TOKEN, request.getLeaseToken())
        );
    }

    @Test
    void 완료된_Request의_실행권을_획득할_수_없다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        startRequest();

        request.complete(LEASE_TOKEN, NOW, RequestExecutionStatus.SUCCEEDED);

        // when
        Optional<RequestExecutionLease> result = service.tryStartExecution(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_DURATION);

        // then
        assertAll(() -> assertTrue(result.isEmpty()),
                () -> assertEquals(1, request.getAttemptCount()),
                () -> assertEquals(RequestExecutionStatus.SUCCEEDED, request.getStatus())
        );
    }

    @Test
    void 취소된_Batch에서는_실행권을_획득할_수_없다() {
        // given
        when(batchRepository.findByIdForUpdate(BATCH_ID)).thenReturn(Optional.of(batch));

        when(batch.getStatus()).thenReturn(CollectionExecutionStatus.CANCELED);

        // when & then
        assertThrows(IllegalStateException.class, () -> service.tryStartExecution(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_DURATION));

        verifyNoInteractions(jobRepository, requestRepository);
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"RUNNING"}, mode = EnumSource.Mode.EXCLUDE)
    void 실행중이지_않은_Job에서는_실행권을_획득하지_못한다(CollectionExecutionStatus jobStatus) {
        // given
        mockParents(jobStatus);

        // when
        Optional<RequestExecutionLease> result = service.tryStartExecution(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_DURATION);

        // then
        assertTrue(result.isEmpty());

        verifyNoInteractions(requestRepository);
    }

    @Test
    void 존재하지_않는_Job에서는_실행권을_획득할_수_없다() {
        // given
        when(batchRepository.findByIdForUpdate(BATCH_ID)).thenReturn(Optional.of(batch));

        when(batch.getStatus()).thenReturn(CollectionExecutionStatus.RUNNING);

        when(jobRepository.findByIdForUpdate(JOB_ID, BATCH_ID)).thenReturn(Optional.empty());

        // when & then
        assertThrows(IllegalArgumentException.class, () -> service.tryStartExecution(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_DURATION));

        verifyNoInteractions(requestRepository);
    }

    @Test
    void 존재하지_않는_Request의_실행권을_획득할_수_없다() {
        // given
        mockRunningParents();

        when(requestRepository.findByIdForUpdate(REQUEST_ID, JOB_ID)).thenReturn(Optional.empty());

        // when
        Optional<RequestExecutionLease> result = service.tryStartExecution(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_DURATION);

        // then
        assertTrue(result.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void LeaseDuration은_양수여야_한다(long seconds) {
        assertThrows(IllegalArgumentException.class, () -> service.tryStartExecution(BATCH_ID, JOB_ID, REQUEST_ID, Duration.ofSeconds(seconds)));

        verifyNoInteractions(batchRepository, jobRepository, requestRepository);
    }

    // ========================================
    // 3. Request 정상 완료
    // ========================================

    @ParameterizedTest
    @EnumSource(value = RequestExecutionStatus.class, names = {"SUCCEEDED", "NO_DATA"})
    void 유효한_Lease로_Request를_완료한다(RequestExecutionStatus result) {
        // given
        mockRunningParents();
        mockRequestLookup();

        startRequest();

        // when
        service.complete(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_TOKEN, result);

        // then
        assertAll(() -> assertEquals(result, request.getStatus()), () -> assertEquals(NOW, request.getCompletedAt()), () -> assertEquals(1, request.getAttemptCount()), () -> assertNull(request.getLeaseToken()), () -> assertNull(request.getLeaseUntil()), () -> assertNull(request.getNextAttemptAt()), () -> assertNull(request.getErrorCode()));
    }

    @Test
    void 잘못된_LeaseToken으로_Request를_완료할_수_없다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        startRequest();

        // when & then
        assertThrows(IllegalStateException.class, () -> service.complete(BATCH_ID, JOB_ID, REQUEST_ID, UUID.randomUUID(), RequestExecutionStatus.SUCCEEDED));

        assertAll(() -> assertEquals(RequestExecutionStatus.RUNNING, request.getStatus()),
                () -> assertEquals(LEASE_TOKEN, request.getLeaseToken()),
                () -> assertNull(request.getCompletedAt())
        );
    }

    @Test
    void 만료된_Lease로_Request를_완료할_수_없다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        request.startExecution(LEASE_TOKEN, NOW.minusSeconds(60), NOW);

        // when & then
        assertThrows(IllegalStateException.class, () -> service.complete(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_TOKEN, RequestExecutionStatus.SUCCEEDED));

        assertAll(() -> assertEquals(RequestExecutionStatus.RUNNING, request.getStatus()),
                () -> assertEquals(LEASE_TOKEN, request.getLeaseToken()),
                () -> assertNull(request.getCompletedAt())
        );
    }

    @Test
    void 종료된_Job에서는_Request의_완료를_반영할_수_없다() {
        // given
        mockParents(CollectionExecutionStatus.CANCELED);

        // when & then
        assertThrows(IllegalStateException.class, () -> service.complete(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_TOKEN, RequestExecutionStatus.SUCCEEDED));

        verifyNoInteractions(requestRepository);
    }

    // ========================================
    // 4. Request 재시도 예약
    // ========================================

    @Test
    void 유효한_Lease로_Request_재시도를_예약한다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        startRequest();

        Duration retryDelay = Duration.ofSeconds(30);

        // when
        service.scheduleRetry(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_TOKEN, retryDelay, "TIMEOUT");

        // then
        assertAll(() -> assertEquals(RequestExecutionStatus.RETRY_PENDING, request.getStatus()),
                () -> assertEquals(NOW.plus(retryDelay), request.getNextAttemptAt()),
                () -> assertEquals(1, request.getAttemptCount()),
                () -> assertEquals("TIMEOUT", request.getErrorCode()),
                () -> assertNull(request.getLeaseToken()),
                () -> assertNull(request.getLeaseUntil()),
                () -> assertNull(request.getCompletedAt())
        );
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void 재시도_대기_시간은_양수여야_한다(long seconds) {
        assertThrows(IllegalArgumentException.class, () -> service.scheduleRetry(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_TOKEN, Duration.ofSeconds(seconds), "TIMEOUT"));

        verifyNoInteractions(batchRepository, jobRepository, requestRepository);
    }

    @Test
    void 만료된_Lease를_회수하면_재시도_대기_상태가_된다() {
        mockRunningParents();
        mockRequestLookup();
        request.startExecution(LEASE_TOKEN, NOW.minusSeconds(60), NOW);

        boolean recovered = service.tryRecoverExpiredExecution(
                BATCH_ID, JOB_ID, REQUEST_ID, Duration.ofSeconds(30), "LEASE_EXPIRED");

        assertTrue(recovered);
        assertAll(
                () -> assertEquals(RequestExecutionStatus.RETRY_PENDING, request.getStatus()),
                () -> assertEquals(NOW.plusSeconds(30), request.getNextAttemptAt()),
                () -> assertEquals("LEASE_EXPIRED", request.getErrorCode()),
                () -> assertEquals(1, request.getAttemptCount()),
                () -> assertNull(request.getLeaseToken()),
                () -> assertNull(request.getLeaseUntil()),
                () -> assertNull(request.getCompletedAt())
        );
        assertThrows(IllegalStateException.class,
                () -> request.complete(LEASE_TOKEN, NOW, RequestExecutionStatus.SUCCEEDED));
    }

    @Test
    void 아직_유효한_Lease는_회수하지_않는다() {
        mockRunningParents();
        mockRequestLookup();
        startRequest();

        boolean recovered = service.tryRecoverExpiredExecution(
                BATCH_ID, JOB_ID, REQUEST_ID, Duration.ofSeconds(30), "LEASE_EXPIRED");

        assertFalse(recovered);
        assertAll(
                () -> assertEquals(RequestExecutionStatus.RUNNING, request.getStatus()),
                () -> assertEquals(LEASE_TOKEN, request.getLeaseToken()),
                () -> assertNull(request.getNextAttemptAt()),
                () -> assertNull(request.getErrorCode())
        );
    }

    // ========================================
    // 5. Request 최종 실패 및 정책 제외
    // ========================================

    @Test
    void 유효한_Lease로_Request의_최종_실패를_반영한다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        startRequest();

        // when
        service.failPermanently(BATCH_ID, JOB_ID, REQUEST_ID, LEASE_TOKEN, "INVALID_RESPONSE");

        // then
        assertAll(() -> assertEquals(RequestExecutionStatus.FAILED_PERMANENT, request.getStatus()),
                () -> assertEquals("INVALID_RESPONSE", request.getErrorCode()),
                () -> assertEquals(NOW, request.getCompletedAt()),
                () -> assertEquals(1, request.getAttemptCount()),
                () -> assertNull(request.getLeaseToken()),
                () -> assertNull(request.getLeaseUntil()),
                () -> assertNull(request.getNextAttemptAt())
        );
    }

    @Test
    void 정책에_따라_실행전_Request를_제외한다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        // when
        service.excludeByPolicy(BATCH_ID, JOB_ID, REQUEST_ID, "OUT_OF_SCOPE");

        // then
        assertAll(() -> assertEquals(RequestExecutionStatus.EXCLUDED_BY_POLICY, request.getStatus()),
                () -> assertEquals("OUT_OF_SCOPE", request.getErrorCode()),
                () -> assertEquals(NOW, request.getCompletedAt()),
                () -> assertEquals(0, request.getAttemptCount()),
                () -> assertNull(request.getLeaseToken()),
                () -> assertNull(request.getLeaseUntil()),
                () -> assertNull(request.getNextAttemptAt())
        );
    }

    @Test
    void 실행중인_Request를_정책으로_제외할_수_없다() {
        // given
        mockRunningParents();
        mockRequestLookup();

        startRequest();

        // when & then
        assertThrows(IllegalStateException.class, () -> service.excludeByPolicy(BATCH_ID, JOB_ID, REQUEST_ID, "OUT_OF_SCOPE"));

        assertAll(() -> assertEquals(RequestExecutionStatus.RUNNING, request.getStatus()),
                () -> assertEquals(LEASE_TOKEN, request.getLeaseToken())
        );
    }
}
