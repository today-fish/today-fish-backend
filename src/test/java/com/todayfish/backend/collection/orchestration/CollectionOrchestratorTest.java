package com.todayfish.backend.collection.orchestration;

import com.todayfish.backend.collection.batch.CollectionBatchService;
import com.todayfish.backend.collection.job.CollectionJobService;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.collection.model.CollectionSchedule;
import com.todayfish.backend.collection.model.ExecutionPurpose;
import com.todayfish.backend.collection.model.JobDefinition;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CollectionOrchestratorTest {

    @Mock
    private CollectionBatchService batchService;

    @Mock
    private CollectionJobService jobService;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private CollectionJobExecutor jobExecutor;

    private CollectionOrchestrator orchestrator;

    private static final UUID BATCH_ID = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");

    private static final UUID AT_JOB_ID = UUID.fromString("550e8400-e29b-41d4-a716-446655440001");

    private static final UUID KMI_JOB_ID = UUID.fromString("550e8400-e29b-41d4-a716-446655440002");

    private static final Instant SCHEDULED_AT = Instant.parse("2026-11-29T21:00:00Z");

    private static final List<String> TARGET_KEYS = List.of("key-1", "key-2");

    private static final List<JobDefinition> DEFINITIONS = List.of(JobDefinition.AT_PUBLIC_API, JobDefinition.KMI_PUBLIC_API);

    @BeforeEach
    void setUp() {
        orchestrator = new CollectionOrchestrator(batchService, jobService, transactionManager);
    }

    private SimpleTransactionStatus stubTransaction() {
        SimpleTransactionStatus status = new SimpleTransactionStatus();

        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(status);

        return status;
    }

    private SimpleTransactionStatus stubBatch(boolean acquired) {
        SimpleTransactionStatus status = stubTransaction();

        when(batchService.getOrCreate(CollectionSchedule.DAILY_COLLECTION, SCHEDULED_AT, ExecutionPurpose.REGULAR)).thenReturn(BATCH_ID);

        when(batchService.tryStart(eq(BATCH_ID), any(Instant.class), eq(TARGET_KEYS))).thenReturn(acquired);

        return status;
    }

    private void stubJobCreation() {
        when(jobService.getOrCreate(BATCH_ID, JobDefinition.AT_PUBLIC_API)).thenReturn(AT_JOB_ID);

        when(jobService.getOrCreate(BATCH_ID, JobDefinition.KMI_PUBLIC_API)).thenReturn(KMI_JOB_ID);
    }

    private void stubJobStart() {
        when(jobService.tryStart(eq(BATCH_ID), eq(AT_JOB_ID), any(Instant.class))).thenReturn(true);

        when(jobService.tryStart(eq(BATCH_ID), eq(KMI_JOB_ID), any(Instant.class))).thenReturn(true);
    }

    private Optional<CollectionExecutionStatus> execute() {
        return orchestrator.execute(SCHEDULED_AT, TARGET_KEYS, DEFINITIONS, jobExecutor);
    }

    @ParameterizedTest
    @CsvSource({"SUCCEEDED, SUCCEEDED, SUCCEEDED", "SUCCEEDED, FAILED, PARTIAL_SUCCESS", "FAILED, SUCCEEDED, PARTIAL_SUCCESS", "FAILED, FAILED, FAILED", "PARTIAL_SUCCESS, SUCCEEDED, PARTIAL_SUCCESS", "SUCCEEDED, PARTIAL_SUCCESS, PARTIAL_SUCCESS", "PARTIAL_SUCCESS, FAILED, PARTIAL_SUCCESS", "FAILED, PARTIAL_SUCCESS, PARTIAL_SUCCESS", "PARTIAL_SUCCESS, PARTIAL_SUCCESS, PARTIAL_SUCCESS"})
    void Job의_실행_결과에_따라_Batch_상태를_산출한다(CollectionExecutionStatus first, CollectionExecutionStatus second, CollectionExecutionStatus expected) {
        CollectionExecutionStatus actual = CollectionOrchestrator.summarize(List.of(first, second));

        assertEquals(expected, actual);
    }

    @Test
    void Job_실행_결과가_비어있으면_예외가_발생한다() {
        assertThrows(IllegalArgumentException.class, () -> CollectionOrchestrator.summarize(List.of()));
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"PENDING", "RUNNING", "CANCELED"})
    void 허용되지_않는_Job_결과로_Batch_상태를_산출할_수_없다(CollectionExecutionStatus status) {
        assertThrows(IllegalArgumentException.class, () -> CollectionOrchestrator.summarize(List.of(CollectionExecutionStatus.SUCCEEDED, status)));
    }

    @Test
    void 모든_Job이_성공하면_Batch도_성공한다() {
        // given
        stubBatch(true);
        stubJobCreation();
        stubJobStart();

        when(jobExecutor.execute(AT_JOB_ID, JobDefinition.AT_PUBLIC_API, SCHEDULED_AT)).thenReturn(JobExecutionOutcome.succeeded());

        when(jobExecutor.execute(KMI_JOB_ID, JobDefinition.KMI_PUBLIC_API, SCHEDULED_AT)).thenReturn(JobExecutionOutcome.succeeded());

        // when
        Optional<CollectionExecutionStatus> result = execute();

        // then
        assertEquals(Optional.of(CollectionExecutionStatus.SUCCEEDED), result);

        verify(jobService).complete(eq(BATCH_ID), eq(AT_JOB_ID), any(Instant.class), eq(CollectionExecutionStatus.SUCCEEDED), isNull());

        verify(jobService).complete(eq(BATCH_ID), eq(KMI_JOB_ID), any(Instant.class), eq(CollectionExecutionStatus.SUCCEEDED), isNull());

        verify(batchService).complete(eq(BATCH_ID), any(Instant.class), eq(CollectionExecutionStatus.SUCCEEDED));
    }

    @Test
    void 일부_Job이_실패하면_다른_Job을_계속_실행하고_부분_성공한다() {
        // given
        stubBatch(true);
        stubJobCreation();
        stubJobStart();

        when(jobExecutor.execute(AT_JOB_ID, JobDefinition.AT_PUBLIC_API, SCHEDULED_AT)).thenReturn(JobExecutionOutcome.failed("AT_API_TIMEOUT"));

        when(jobExecutor.execute(KMI_JOB_ID, JobDefinition.KMI_PUBLIC_API, SCHEDULED_AT)).thenReturn(JobExecutionOutcome.succeeded());

        // when
        Optional<CollectionExecutionStatus> result = execute();

        // then
        assertEquals(Optional.of(CollectionExecutionStatus.PARTIAL_SUCCESS), result);

        verify(jobService).complete(eq(BATCH_ID), eq(AT_JOB_ID), any(Instant.class), eq(CollectionExecutionStatus.FAILED), eq("AT_API_TIMEOUT"));

        verify(jobService).complete(eq(BATCH_ID), eq(KMI_JOB_ID), any(Instant.class), eq(CollectionExecutionStatus.SUCCEEDED), isNull());

        verify(batchService).complete(eq(BATCH_ID), any(Instant.class), eq(CollectionExecutionStatus.PARTIAL_SUCCESS));
    }

    @Test
    void 모든_Job이_실패하면_Batch도_실패한다() {
        // given
        stubBatch(true);
        stubJobCreation();
        stubJobStart();

        when(jobExecutor.execute(AT_JOB_ID, JobDefinition.AT_PUBLIC_API, SCHEDULED_AT)).thenReturn(JobExecutionOutcome.failed("AT_API_ERROR"));

        when(jobExecutor.execute(KMI_JOB_ID, JobDefinition.KMI_PUBLIC_API, SCHEDULED_AT)).thenReturn(JobExecutionOutcome.failed("KMI_API_ERROR"));

        // when
        Optional<CollectionExecutionStatus> result = execute();

        // then
        assertEquals(Optional.of(CollectionExecutionStatus.FAILED), result);

        verify(jobService).complete(eq(BATCH_ID), eq(AT_JOB_ID), any(Instant.class), eq(CollectionExecutionStatus.FAILED), eq("AT_API_ERROR"));

        verify(jobService).complete(eq(BATCH_ID), eq(KMI_JOB_ID), any(Instant.class), eq(CollectionExecutionStatus.FAILED), eq("KMI_API_ERROR"));

        verify(batchService).complete(eq(BATCH_ID), any(Instant.class), eq(CollectionExecutionStatus.FAILED));
    }

    @Test
    void 부분_성공한_Job의_오류_코드를_저장하고_Batch도_부분_성공으로_완료한다() {
        stubBatch(true);
        stubJobCreation();
        stubJobStart();

        when(jobExecutor.execute(AT_JOB_ID, JobDefinition.AT_PUBLIC_API, SCHEDULED_AT))
                .thenReturn(JobExecutionOutcome.partialSuccess("AT_PARTIAL_ERROR"));
        when(jobExecutor.execute(KMI_JOB_ID, JobDefinition.KMI_PUBLIC_API, SCHEDULED_AT))
                .thenReturn(JobExecutionOutcome.succeeded());

        Optional<CollectionExecutionStatus> result = execute();

        assertEquals(Optional.of(CollectionExecutionStatus.PARTIAL_SUCCESS), result);
        verify(jobService).complete(eq(BATCH_ID), eq(AT_JOB_ID), any(Instant.class),
                eq(CollectionExecutionStatus.PARTIAL_SUCCESS), eq("AT_PARTIAL_ERROR"));
        verify(jobService).complete(eq(BATCH_ID), eq(KMI_JOB_ID), any(Instant.class),
                eq(CollectionExecutionStatus.SUCCEEDED), isNull());
        verify(batchService).complete(eq(BATCH_ID), any(Instant.class),
                eq(CollectionExecutionStatus.PARTIAL_SUCCESS));
    }

    @Test
    void Batch_실행권을_획득하지_못하면_후속_작업을_실행하지_않는다() {
        // given
        SimpleTransactionStatus transactionStatus = stubBatch(false);

        // when
        Optional<CollectionExecutionStatus> result = execute();

        // then
        assertTrue(result.isEmpty());

        verify(batchService).getOrCreate(CollectionSchedule.DAILY_COLLECTION, SCHEDULED_AT, ExecutionPurpose.REGULAR);

        verify(batchService).tryStart(eq(BATCH_ID), any(Instant.class), eq(TARGET_KEYS));

        verify(transactionManager).commit(transactionStatus);

        verifyNoInteractions(jobService, jobExecutor);

        verify(batchService, never()).complete(any(UUID.class), any(Instant.class), any(CollectionExecutionStatus.class));
    }

    @Test
    void 실행_준비_트랜잭션의_커밋_이후_Job을_시작한다() {
        // given
        SimpleTransactionStatus transactionStatus = stubBatch(true);

        stubJobCreation();

        AtomicBoolean committed = new AtomicBoolean(false);

        doAnswer(invocation -> {
            committed.set(true);
            return null;
        }).when(transactionManager).commit(transactionStatus);

        when(jobService.tryStart(eq(BATCH_ID), any(UUID.class), any(Instant.class))).thenAnswer(invocation -> {

            assertTrue(committed.get(), "실행 준비 커밋 전에 Job이 시작됨");

            return true;
        });

        when(jobExecutor.execute(any(UUID.class), any(JobDefinition.class), eq(SCHEDULED_AT))).thenReturn(JobExecutionOutcome.succeeded());

        // when
        Optional<CollectionExecutionStatus> result = execute();

        // then
        assertEquals(Optional.of(CollectionExecutionStatus.SUCCEEDED), result);

        InOrder inOrder = inOrder(transactionManager, batchService, jobService);

        inOrder.verify(transactionManager).getTransaction(any(TransactionDefinition.class));

        inOrder.verify(batchService).getOrCreate(CollectionSchedule.DAILY_COLLECTION, SCHEDULED_AT, ExecutionPurpose.REGULAR);

        inOrder.verify(batchService).tryStart(eq(BATCH_ID), any(Instant.class), eq(TARGET_KEYS));

        inOrder.verify(jobService).getOrCreate(BATCH_ID, JobDefinition.AT_PUBLIC_API);

        inOrder.verify(jobService).getOrCreate(BATCH_ID, JobDefinition.KMI_PUBLIC_API);

        inOrder.verify(transactionManager).commit(transactionStatus);

        verify(jobService, times(2)).tryStart(eq(BATCH_ID), any(UUID.class), any(Instant.class));
    }

    @Test
    void Job_생성_중_예외가_발생하면_실행_준비를_롤백한다() {
        // given
        SimpleTransactionStatus transactionStatus = stubBatch(true);

        when(jobService.getOrCreate(BATCH_ID, JobDefinition.AT_PUBLIC_API)).thenReturn(AT_JOB_ID);

        IllegalStateException expected = new IllegalStateException("Job creation failed");

        when(jobService.getOrCreate(BATCH_ID, JobDefinition.KMI_PUBLIC_API)).thenThrow(expected);

        // when
        IllegalStateException actual = assertThrows(IllegalStateException.class, () -> execute());

        // then
        assertSame(expected, actual);

        verify(transactionManager).rollback(transactionStatus);

        verify(transactionManager, never()).commit(any());

        verify(jobService, never()).tryStart(any(UUID.class), any(UUID.class), any(Instant.class));

        verifyNoInteractions(jobExecutor);

        verify(batchService, never()).complete(any(UUID.class), any(Instant.class), any(CollectionExecutionStatus.class));
    }

    @Test
    void Batch_시작_중_예외가_발생하면_준비_트랜잭션을_롤백한다() {
        SimpleTransactionStatus transactionStatus = stubTransaction();
        when(batchService.getOrCreate(CollectionSchedule.DAILY_COLLECTION, SCHEDULED_AT,
                ExecutionPurpose.REGULAR)).thenReturn(BATCH_ID);
        IllegalStateException expected = new IllegalStateException("Batch start failed");
        when(batchService.tryStart(eq(BATCH_ID), any(Instant.class), eq(TARGET_KEYS)))
                .thenThrow(expected);

        IllegalStateException actual = assertThrows(IllegalStateException.class, this::execute);

        assertSame(expected, actual);
        verify(transactionManager).rollback(transactionStatus);
        verify(transactionManager, never()).commit(any());
        verifyNoInteractions(jobService, jobExecutor);
        verify(batchService, never()).complete(any(UUID.class), any(Instant.class),
                any(CollectionExecutionStatus.class));
    }

    @Test
    void 서로_다른_Job은_독립적인_Worker에서_실행한다() {
        // given
        stubBatch(true);
        stubJobCreation();
        stubJobStart();

        CountDownLatch entered = new CountDownLatch(2);

        when(jobExecutor.execute(any(UUID.class), any(JobDefinition.class), eq(SCHEDULED_AT))).thenAnswer(invocation -> {

            entered.countDown();

            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS), "두 Job이 동시에 실행되지 않음");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();

                throw new IllegalStateException("Worker interrupted", e);
            }

            return JobExecutionOutcome.succeeded();
        });

        // when
        Optional<CollectionExecutionStatus> result = execute();

        // then
        assertEquals(Optional.of(CollectionExecutionStatus.SUCCEEDED), result);

        assertEquals(0L, entered.getCount());

        verify(jobExecutor, times(2)).execute(any(UUID.class), any(JobDefinition.class), eq(SCHEDULED_AT));
    }

    @Test
    void 모든_Job이_완료된_이후_Batch를_완료한다() {
        // given
        stubBatch(true);
        stubJobCreation();
        stubJobStart();

        when(jobExecutor.execute(any(UUID.class), any(JobDefinition.class), eq(SCHEDULED_AT))).thenReturn(JobExecutionOutcome.succeeded());

        // Batch 완료가 요청되는 바로 그 시점에
        // 두 Job의 완료 호출이 존재하는지 검증한다.
        doAnswer(invocation -> {

            verify(jobService).complete(eq(BATCH_ID), eq(AT_JOB_ID), any(Instant.class), eq(CollectionExecutionStatus.SUCCEEDED), isNull());

            verify(jobService).complete(eq(BATCH_ID), eq(KMI_JOB_ID), any(Instant.class), eq(CollectionExecutionStatus.SUCCEEDED), isNull());

            return null;

        }).when(batchService).complete(eq(BATCH_ID), any(Instant.class), eq(CollectionExecutionStatus.SUCCEEDED));

        // when
        Optional<CollectionExecutionStatus> result = execute();

        // then
        assertEquals(Optional.of(CollectionExecutionStatus.SUCCEEDED), result);

        verify(batchService).complete(eq(BATCH_ID), any(Instant.class), eq(CollectionExecutionStatus.SUCCEEDED));
    }

    @Test
    void Job_실행_예외가_발생하면_실패를_기록하고_Batch를_부분_성공으로_완료한다() {
        // given
        stubBatch(true);
        stubJobCreation();
        stubJobStart();

        when(jobExecutor.execute(
                AT_JOB_ID,
                JobDefinition.AT_PUBLIC_API,
                SCHEDULED_AT
        )).thenThrow(
                new IllegalStateException("Unexpected execution error")
        );

        when(jobExecutor.execute(
                KMI_JOB_ID,
                JobDefinition.KMI_PUBLIC_API,
                SCHEDULED_AT
        )).thenReturn(JobExecutionOutcome.succeeded());

        // when
        Optional<CollectionExecutionStatus> result = execute();

        // then
        assertEquals(
                Optional.of(CollectionExecutionStatus.PARTIAL_SUCCESS),
                result
        );

        verify(jobService).complete(
                eq(BATCH_ID),
                eq(AT_JOB_ID),
                any(Instant.class),
                eq(CollectionExecutionStatus.FAILED),
                eq("JOB_EXECUTION_ERROR")
        );

        verify(jobService).complete(
                eq(BATCH_ID),
                eq(KMI_JOB_ID),
                any(Instant.class),
                eq(CollectionExecutionStatus.SUCCEEDED),
                isNull()
        );

        verify(batchService).complete(
                eq(BATCH_ID),
                any(Instant.class),
                eq(CollectionExecutionStatus.PARTIAL_SUCCESS)
        );
    }

    @Test
    void Job_실행권을_획득하지_못하면_해당_수집기를_호출하지_않는다() {
        // given
        stubBatch(true);
        stubJobCreation();

        when(jobService.tryStart(eq(BATCH_ID), eq(AT_JOB_ID), any(Instant.class))).thenReturn(false);

        when(jobService.tryStart(eq(BATCH_ID), eq(KMI_JOB_ID), any(Instant.class))).thenReturn(true);

        when(jobExecutor.execute(KMI_JOB_ID, JobDefinition.KMI_PUBLIC_API, SCHEDULED_AT)).thenReturn(JobExecutionOutcome.succeeded());

        // when
        CompletionException exception = assertThrows(CompletionException.class, () -> execute());

        // then
        assertInstanceOf(IllegalStateException.class, exception.getCause());

        verify(jobExecutor, never()).execute(eq(AT_JOB_ID), any(JobDefinition.class), any(Instant.class));

        verify(jobExecutor).execute(KMI_JOB_ID, JobDefinition.KMI_PUBLIC_API, SCHEDULED_AT);

        verify(batchService, never()).complete(any(UUID.class), any(Instant.class), any(CollectionExecutionStatus.class));
    }

    @Test
    void Job의_실행_결과_저장에_실패하면_Batch를_완료하지_않는다() {
        // given
        stubBatch(true);
        stubJobCreation();
        stubJobStart();

        when(jobExecutor.execute(any(UUID.class), any(JobDefinition.class), eq(SCHEDULED_AT))).thenReturn(JobExecutionOutcome.succeeded());

        IllegalStateException expected = new IllegalStateException("Job completion failed");

        doThrow(expected).when(jobService).complete(eq(BATCH_ID), eq(AT_JOB_ID), any(Instant.class), eq(CollectionExecutionStatus.SUCCEEDED), isNull());

        // when
        CompletionException actual = assertThrows(CompletionException.class, () -> execute());

        // then
        assertSame(expected, actual.getCause());

        verify(jobService).complete(eq(BATCH_ID), eq(KMI_JOB_ID), any(Instant.class), eq(CollectionExecutionStatus.SUCCEEDED), isNull());

        verify(batchService, never()).complete(any(UUID.class), any(Instant.class), any(CollectionExecutionStatus.class));
    }

    @Test
    void Batch_완료_저장에_실패하면_예외를_전달한다() {
        stubBatch(true);
        stubJobCreation();
        stubJobStart();
        when(jobExecutor.execute(any(UUID.class), any(JobDefinition.class), eq(SCHEDULED_AT)))
                .thenReturn(JobExecutionOutcome.succeeded());
        IllegalStateException expected = new IllegalStateException("Batch completion failed");
        doThrow(expected).when(batchService).complete(eq(BATCH_ID), any(Instant.class),
                eq(CollectionExecutionStatus.SUCCEEDED));

        IllegalStateException actual = assertThrows(IllegalStateException.class, this::execute);

        assertSame(expected, actual);
        verify(jobService).complete(eq(BATCH_ID), eq(AT_JOB_ID), any(Instant.class),
                eq(CollectionExecutionStatus.SUCCEEDED), isNull());
        verify(jobService).complete(eq(BATCH_ID), eq(KMI_JOB_ID), any(Instant.class),
                eq(CollectionExecutionStatus.SUCCEEDED), isNull());
        verify(batchService).complete(eq(BATCH_ID), any(Instant.class),
                eq(CollectionExecutionStatus.SUCCEEDED));
    }

    @Test
    void 실행할_JobDefinition이_없으면_예외가_발생한다() {
        assertThrows(IllegalArgumentException.class, () -> orchestrator.execute(SCHEDULED_AT, TARGET_KEYS, List.of(), jobExecutor));

        verifyNoInteractions(batchService, jobService, jobExecutor, transactionManager);
    }

    @Test
    void 중복된_JobDefinition이_있으면_예외가_발생한다() {
        List<JobDefinition> duplicates = List.of(JobDefinition.AT_PUBLIC_API, JobDefinition.AT_PUBLIC_API);

        assertThrows(IllegalArgumentException.class, () -> orchestrator.execute(SCHEDULED_AT, TARGET_KEYS, duplicates, jobExecutor));

        verifyNoInteractions(batchService, jobService, jobExecutor, transactionManager);
    }

    @Test
    void 예정_실행_시각이_null이면_예외가_발생한다() {
        assertThrows(NullPointerException.class, () -> orchestrator.execute(null, TARGET_KEYS, DEFINITIONS, jobExecutor));

        verifyNoInteractions(batchService, jobService, jobExecutor, transactionManager);
    }

    @Test
    void 게시_대상_키_목록이_null이면_예외가_발생한다() {
        assertThrows(NullPointerException.class, () -> orchestrator.execute(SCHEDULED_AT, null, DEFINITIONS, jobExecutor));

        verifyNoInteractions(batchService, jobService, jobExecutor, transactionManager);
    }

    @Test
    void JobDefinition_목록이_null이면_예외가_발생한다() {
        assertThrows(NullPointerException.class, () -> orchestrator.execute(SCHEDULED_AT, TARGET_KEYS, null, jobExecutor));

        verifyNoInteractions(batchService, jobService, jobExecutor, transactionManager);
    }

    @Test
    void JobExecutor가_null이면_예외가_발생한다() {
        assertThrows(NullPointerException.class, () -> orchestrator.execute(SCHEDULED_AT, TARGET_KEYS, DEFINITIONS, null));

        verifyNoInteractions(batchService, jobService, transactionManager);
    }

    @Test
    void Job_실행_결과가_null이면_실패를_기록한다() {
        // given
        stubBatch(true);
        stubJobCreation();
        stubJobStart();

        when(jobExecutor.execute(
                AT_JOB_ID,
                JobDefinition.AT_PUBLIC_API,
                SCHEDULED_AT
        )).thenReturn(null);

        when(jobExecutor.execute(
                KMI_JOB_ID,
                JobDefinition.KMI_PUBLIC_API,
                SCHEDULED_AT
        )).thenReturn(JobExecutionOutcome.succeeded());

        // when
        Optional<CollectionExecutionStatus> result = execute();

        // then
        assertEquals(
                Optional.of(CollectionExecutionStatus.PARTIAL_SUCCESS),
                result
        );

        verify(jobService).complete(
                eq(BATCH_ID),
                eq(AT_JOB_ID),
                any(Instant.class),
                eq(CollectionExecutionStatus.FAILED),
                eq("JOB_RESULT_NULL")
        );

        verify(jobService).complete(
                eq(BATCH_ID),
                eq(KMI_JOB_ID),
                any(Instant.class),
                eq(CollectionExecutionStatus.SUCCEEDED),
                isNull()
        );

        verify(batchService).complete(
                eq(BATCH_ID),
                any(Instant.class),
                eq(CollectionExecutionStatus.PARTIAL_SUCCESS)
        );
    }

    @Test
    void 모든_Job에서_실행_예외가_발생하면_Batch를_실패로_완료한다() {
        // given
        stubBatch(true);
        stubJobCreation();
        stubJobStart();

        when(jobExecutor.execute(
                any(UUID.class),
                any(JobDefinition.class),
                eq(SCHEDULED_AT)
        )).thenThrow(
                new IllegalStateException("Execution failed")
        );

        // when
        Optional<CollectionExecutionStatus> result = execute();

        // then
        assertEquals(
                Optional.of(CollectionExecutionStatus.FAILED),
                result
        );

        verify(jobService, times(2)).complete(
                eq(BATCH_ID),
                any(UUID.class),
                any(Instant.class),
                eq(CollectionExecutionStatus.FAILED),
                eq("JOB_EXECUTION_ERROR")
        );

        verify(batchService).complete(
                eq(BATCH_ID),
                any(Instant.class),
                eq(CollectionExecutionStatus.FAILED)
        );
    }

    @Test
    void 하나의_Job만_있는_Batch를_실행할_수_있다() {
        // given
        stubBatch(true);

        when(jobService.getOrCreate(
                BATCH_ID,
                JobDefinition.AT_PUBLIC_API
        )).thenReturn(AT_JOB_ID);

        when(jobService.tryStart(
                eq(BATCH_ID),
                eq(AT_JOB_ID),
                any(Instant.class)
        )).thenReturn(true);

        when(jobExecutor.execute(
                AT_JOB_ID,
                JobDefinition.AT_PUBLIC_API,
                SCHEDULED_AT
        )).thenReturn(JobExecutionOutcome.succeeded());

        // when
        Optional<CollectionExecutionStatus> result =
                orchestrator.execute(
                        SCHEDULED_AT,
                        TARGET_KEYS,
                        List.of(JobDefinition.AT_PUBLIC_API),
                        jobExecutor
                );

        // then
        assertEquals(
                Optional.of(CollectionExecutionStatus.SUCCEEDED),
                result
        );

        verify(jobExecutor, times(1)).execute(
                AT_JOB_ID,
                JobDefinition.AT_PUBLIC_API,
                SCHEDULED_AT
        );

        verify(jobExecutor, never()).execute(
                any(UUID.class),
                eq(JobDefinition.KMI_PUBLIC_API),
                any(Instant.class)
        );

        verify(jobService).complete(
                eq(BATCH_ID),
                eq(AT_JOB_ID),
                any(Instant.class),
                eq(CollectionExecutionStatus.SUCCEEDED),
                isNull()
        );

        verify(batchService).complete(
                eq(BATCH_ID),
                any(Instant.class),
                eq(CollectionExecutionStatus.SUCCEEDED)
        );
    }

    @Test
    void JobDefinition_목록에_null_요소가_있으면_실행_전에_거부한다() {
        List<JobDefinition> definitions = Arrays.asList(
                JobDefinition.AT_PUBLIC_API,
                null
        );

        assertThrows(
                NullPointerException.class,
                () -> orchestrator.execute(
                        SCHEDULED_AT,
                        TARGET_KEYS,
                        definitions,
                        jobExecutor
                )
        );

        verifyNoInteractions(
                batchService,
                jobService,
                transactionManager,
                jobExecutor
        );
    }

    @Test
    void 게시_대상_키_목록에_null_요소가_있으면_실행_전에_거부한다() {
        List<String> targetKeys = Arrays.asList(
                "key-1",
                null
        );

        assertThrows(
                NullPointerException.class,
                () -> orchestrator.execute(
                        SCHEDULED_AT,
                        targetKeys,
                        DEFINITIONS,
                        jobExecutor
                )
        );

        verifyNoInteractions(
                batchService,
                jobService,
                transactionManager,
                jobExecutor
        );
    }
}
