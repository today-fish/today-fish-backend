package com.todayfish.backend.collection;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.batch.CollectionBatchRepository;
import com.todayfish.backend.collection.batch.CollectionBatchService;
import com.todayfish.backend.collection.job.CollectionJob;
import com.todayfish.backend.collection.job.CollectionJobRepository;
import com.todayfish.backend.collection.job.CollectionJobService;
import com.todayfish.backend.collection.model.*;
import com.todayfish.backend.collection.orchestration.CollectionExecutionPlan;
import com.todayfish.backend.collection.orchestration.CollectionJobExecutor;
import com.todayfish.backend.collection.orchestration.CollectionOrchestrator;
import com.todayfish.backend.collection.orchestration.JobExecutionOutcome;
import com.todayfish.backend.collection.scheduling.CollectionScheduler;
import com.todayfish.backend.config.TestcontainersConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
@Import({
        TestcontainersConfig.class,
        CollectionBatchService.class,
        CollectionJobService.class,
        CollectionOrchestrator.class
})
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Execution(ExecutionMode.SAME_THREAD)
public class CollectionExecutionIntegrationTest {

    @Autowired
    private CollectionOrchestrator orchestrator;

    @Autowired
    private CollectionBatchService batchService;

    @Autowired
    private CollectionBatchRepository batchRepository;

    @Autowired
    private CollectionJobRepository jobRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final Instant SCHEDULED_AT =
            Instant.parse("2026-01-18T21:00:00Z");

    private static final List<String> TARGET_KEYS =
            List.of("test-key-1", "test-key-2");

    private static final List<JobDefinition> DEFINITIONS =
            List.of(
                    JobDefinition.AT_PUBLIC_API,
                    JobDefinition.KMI_PUBLIC_API
            );

    private static final String BATCH_KEY =
            ExecutionKeyGenerator.generateBatchKey(
                    CollectionSchedule.DAILY_COLLECTION,
                    SCHEDULED_AT,
                    ExecutionPurpose.REGULAR
            );

    private boolean cleanupEnabled;

    @BeforeEach
    void setUp() {
        assertEquals(
                "todayfish_test",
                jdbcTemplate.queryForObject(
                        "SELECT current_database()",
                        String.class
                )
        );

        assertTrue(
                batchRepository.findByExecutionKey(BATCH_KEY).isEmpty(),
                "Previous test data remains"
        );

        cleanupEnabled = true;
    }

    @AfterEach
    void tearDown() {
        if (!cleanupEnabled) {
            return;
        }

        jdbcTemplate.update("""
                DELETE FROM collection_job
                WHERE batch_id IN (
                    SELECT id
                    FROM collection_batch
                    WHERE execution_key = ?
                )
                """, BATCH_KEY);

        jdbcTemplate.update("""
                DELETE FROM collection_batch
                WHERE execution_key = ?
                """, BATCH_KEY);
    }

    private Optional<CollectionExecutionStatus> execute(
            CollectionJobExecutor executor
    ) {
        return orchestrator.execute(
                SCHEDULED_AT,
                TARGET_KEYS,
                DEFINITIONS,
                executor
        );
    }

    private CollectionBatch findBatch() {
        return batchRepository.findByExecutionKey(BATCH_KEY).orElseThrow();
    }

    private CollectionJob findJob(JobDefinition definition) {
        UUID batchId = findBatch().getId();

        String executionKey =
                ExecutionKeyGenerator.generateJobKey(
                        batchId,
                        definition
                );

        return jobRepository.findByExecutionKey(executionKey).orElseThrow();
    }

    private void assertCompletedBatch(
            CollectionExecutionStatus expected
    ) {
        CollectionBatch batch = findBatch();

        assertAll(
                () -> assertEquals(expected, batch.getStatus()),
                () -> assertEquals(
                        SCHEDULED_AT,
                        batch.getScheduledAt()
                ),
                () -> assertEquals(
                        TARGET_KEYS,
                        batch.getTargetInsightKeys()
                ),
                () -> assertNotNull(batch.getStartedAt()),
                () -> assertNotNull(batch.getCompletedAt())
        );

        assertFalse(batch.getCompletedAt().isBefore(batch.getStartedAt()));
    }

    private void assertCompletedJob(
            JobDefinition definition,
            CollectionExecutionStatus expected,
            String expectedErrorCode
    ) {
        CollectionJob job = findJob(definition);

        assertAll(
                () -> assertEquals(expected, job.getStatus()),
                () -> assertEquals(
                        expectedErrorCode,
                        job.getErrorCode()
                ),
                () -> assertEquals(
                        SCHEDULED_AT,
                        job.getScheduledAt()
                ),
                () -> assertNotNull(job.getStartedAt()),
                () -> assertNotNull(job.getCompletedAt())
        );

        assertFalse(job.getCompletedAt().isBefore(job.getStartedAt()));
    }

    @ParameterizedTest
    @CsvSource({
            "SUCCEEDED, SUCCEEDED, SUCCEEDED",
            "SUCCEEDED, FAILED, PARTIAL_SUCCESS",
            "FAILED, FAILED, FAILED"
    })
    void Job의_실행_결과에_따라_Batch의_최종_상태를_저장한다(
            CollectionExecutionStatus atStatus,
            CollectionExecutionStatus kmiStatus,
            CollectionExecutionStatus expected
    ) {
        // given
        CollectionJobExecutor executor =
                (jobId, definition, scheduledAt) -> {

                    CollectionExecutionStatus status = definition == JobDefinition.AT_PUBLIC_API
                            ? atStatus
                            : kmiStatus;

                    return status == CollectionExecutionStatus.SUCCEEDED
                            ? JobExecutionOutcome.succeeded() : JobExecutionOutcome.failed("API_ERROR");
                };

        // when
        Optional<CollectionExecutionStatus> result =
                execute(executor);

        // then
        assertEquals(Optional.of(expected), result);

        assertCompletedBatch(expected);

        assertCompletedJob(
                JobDefinition.AT_PUBLIC_API,
                atStatus,
                atStatus == CollectionExecutionStatus.FAILED
                        ? "API_ERROR"
                        : null
        );

        assertCompletedJob(
                JobDefinition.KMI_PUBLIC_API,
                kmiStatus,
                kmiStatus == CollectionExecutionStatus.FAILED
                        ? "API_ERROR"
                        : null
        );

        assertEquals(
                2,
                jobRepository.findAllByBatch_Id(
                        findBatch().getId()
                ).size()
        );
    }

    @Test
    void Job_실행_예외가_발생하면_실패_상태를_저장한다() {
        // given
        CollectionJobExecutor executor = (jobId, definition, scheduledAt) -> {
            if (definition == JobDefinition.AT_PUBLIC_API) {
                throw new IllegalStateException("Unexpected execution error");
            }
            return JobExecutionOutcome.succeeded();
        };

        // when
        Optional<CollectionExecutionStatus> result = execute(executor);

        // then
        assertEquals(Optional.of(CollectionExecutionStatus.PARTIAL_SUCCESS), result);

        assertCompletedJob(
                JobDefinition.AT_PUBLIC_API,
                CollectionExecutionStatus.FAILED,
                "JOB_EXECUTION_ERROR"
        );

        assertCompletedJob(
                JobDefinition.KMI_PUBLIC_API,
                CollectionExecutionStatus.SUCCEEDED,
                null
        );

        assertCompletedBatch(CollectionExecutionStatus.PARTIAL_SUCCESS);
    }

    @Test
    void 부분_성공한_Job의_상태와_오류_코드를_DB에_저장한다() {
        CollectionJobExecutor executor = (jobId, definition, scheduledAt) ->
                definition == JobDefinition.AT_PUBLIC_API
                        ? JobExecutionOutcome.partialSuccess("AT_PARTIAL_ERROR")
                        : JobExecutionOutcome.succeeded();

        Optional<CollectionExecutionStatus> result = execute(executor);

        assertEquals(Optional.of(CollectionExecutionStatus.PARTIAL_SUCCESS), result);
        assertCompletedJob(JobDefinition.AT_PUBLIC_API,
                CollectionExecutionStatus.PARTIAL_SUCCESS, "AT_PARTIAL_ERROR");
        assertCompletedJob(JobDefinition.KMI_PUBLIC_API,
                CollectionExecutionStatus.SUCCEEDED, null);
        assertCompletedBatch(CollectionExecutionStatus.PARTIAL_SUCCESS);
    }

    @Test
    void Job_실행_결과가_null이면_실패_상태를_저장한다() {
        // given
        CollectionJobExecutor executor = (jobId, definition, scheduledAt) -> {
            if (definition == JobDefinition.AT_PUBLIC_API) {
                return null;
            }
            return JobExecutionOutcome.succeeded();
        };

        // when
        Optional<CollectionExecutionStatus> result = execute(executor);

        // then
        assertEquals(Optional.of(CollectionExecutionStatus.PARTIAL_SUCCESS), result);

        assertCompletedJob(
                JobDefinition.AT_PUBLIC_API,
                CollectionExecutionStatus.FAILED,
                "JOB_RESULT_NULL"
        );

        assertCompletedJob(
                JobDefinition.KMI_PUBLIC_API,
                CollectionExecutionStatus.SUCCEEDED,
                null
        );

        assertCompletedBatch(CollectionExecutionStatus.PARTIAL_SUCCESS);
    }

    private void withCheckConstraint(
            String table,
            String constraint,
            String condition,
            Runnable test
    ) {
        jdbcTemplate.execute("""
                ALTER TABLE %s
                ADD CONSTRAINT %s
                CHECK (%s)
                """.formatted(
                table,
                constraint,
                condition
        ));

        try {
            test.run();
        } finally {
            jdbcTemplate.execute("""
                    ALTER TABLE %s
                    DROP CONSTRAINT %s
                    """.formatted(table, constraint));
        }
    }

    private void assertCheckViolation(
            Throwable throwable,
            String constraint
    ) {
        for (
                Throwable cause = throwable;
                cause != null;
                cause = cause.getCause()
        ) {
            if (cause instanceof SQLException sqlException
                    && "23514".equals(sqlException.getSQLState())
                    && sqlException.getMessage().contains(constraint)) {
                return;
            }
        }

        fail("Expected CHECK constraint violation: " + constraint, throwable);
    }

    @Test
    void Job_생성에_실패하면_전체_실행_준비를_롤백한다() {
        AtomicInteger executionCount = new AtomicInteger();

        CollectionJobExecutor executor = (jobId, definition, scheduledAt) -> {
            executionCount.incrementAndGet();
            return JobExecutionOutcome.succeeded();
        };

        withCheckConstraint(
                "collection_job",
                "it_reject_kmi_insert",
                """
                        scheduled_at <> TIMESTAMPTZ '2026-01-18 21:00:00+00'
                        OR dataset <> 'KMI'
                        """,
                () -> {
                    RuntimeException exception = assertThrows(RuntimeException.class,
                            () -> execute(executor));

                    assertCheckViolation(exception, "it_reject_kmi_insert");
                }
        );

        assertTrue(batchRepository.findByExecutionKey(BATCH_KEY).isEmpty());

        Long remainingJobs = jdbcTemplate.queryForObject(
                """
                        SELECT COUNT(*)
                        FROM collection_job
                        WHERE scheduled_at = ?
                        """,
                Long.class,
                SCHEDULED_AT.atOffset(ZoneOffset.UTC)
        );

        assertEquals(0L, remainingJobs.longValue());

        assertEquals(0, executionCount.get());
    }

    @Test
    void 동시에_요청한_동일_Batch는_한번만_실행한다() throws Exception {

        // given
        AtomicInteger executionCount = new AtomicInteger();

        CollectionJobExecutor executor = (jobId, definition, scheduledAt) -> {
            executionCount.incrementAndGet();
            return JobExecutionOutcome.succeeded();
        };

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        Callable<Optional<CollectionExecutionStatus>> task = () -> {
            ready.countDown();

            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Concurrent execution start timeout");
            }
            return execute(executor);
        };

        // when
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {

            Future<Optional<CollectionExecutionStatus>> first = pool.submit(task);

            Future<Optional<CollectionExecutionStatus>> second = pool.submit(task);

            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
            } finally {
                start.countDown();
            }

            List<Optional<CollectionExecutionStatus>> results = List.of(
                    first.get(20, TimeUnit.SECONDS),
                    second.get(20, TimeUnit.SECONDS)
            );

            // then
            assertEquals(1L, results.stream()
                    .filter(Optional::isPresent)
                    .count()
            );

            assertTrue(results.contains(Optional.of(CollectionExecutionStatus.SUCCEEDED)));

            assertTrue(results.contains(Optional.empty()));
        }

        assertEquals(2, executionCount.get());

        assertCompletedBatch(CollectionExecutionStatus.SUCCEEDED);

        assertEquals(2, jobRepository.findAllByBatch_Id(findBatch().getId()).size());
    }

    @Test
    void 첫_실행이_진행_중일_때_동일_Batch의_두번째_실행을_건너뛴다() throws Exception {
        CountDownLatch firstJobStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger executionCount = new AtomicInteger();

        CollectionJobExecutor firstExecutor = (jobId, definition, scheduledAt) -> {
            executionCount.incrementAndGet();
            firstJobStarted.countDown();
            try {
                if (!releaseFirst.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("First execution release timeout");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("First execution interrupted", e);
            }
            return JobExecutionOutcome.succeeded();
        };

        CollectionJobExecutor secondExecutor = (jobId, definition, scheduledAt) -> {
            executionCount.incrementAndGet();
            return JobExecutionOutcome.succeeded();
        };

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Optional<CollectionExecutionStatus>> first =
                    pool.submit(() -> execute(firstExecutor));

            try {
                assertTrue(firstJobStarted.await(10, TimeUnit.SECONDS));
                assertEquals(CollectionExecutionStatus.RUNNING, findBatch().getStatus());

                Optional<CollectionExecutionStatus> second = execute(secondExecutor);

                assertTrue(second.isEmpty());
                assertEquals(CollectionExecutionStatus.RUNNING, findBatch().getStatus());
            } finally {
                releaseFirst.countDown();
            }

            assertEquals(Optional.of(CollectionExecutionStatus.SUCCEEDED),
                    first.get(20, TimeUnit.SECONDS));
        }

        assertEquals(2, executionCount.get());
        assertCompletedBatch(CollectionExecutionStatus.SUCCEEDED);
        assertEquals(2, jobRepository.findAllByBatch_Id(findBatch().getId()).size());
    }

    @Test
    void 완료된_회차를_다시_요청하면_기존_실행_결과를_변경하지_않는다() {
        AtomicInteger executionCount = new AtomicInteger();
        CollectionJobExecutor executor = (jobId, definition, scheduledAt) -> {
            executionCount.incrementAndGet();
            return JobExecutionOutcome.succeeded();
        };

        assertEquals(Optional.of(CollectionExecutionStatus.SUCCEEDED), execute(executor));
        CollectionBatch completedBatch = findBatch();
        CollectionJob completedAtJob = findJob(JobDefinition.AT_PUBLIC_API);
        CollectionJob completedKmiJob = findJob(JobDefinition.KMI_PUBLIC_API);

        Optional<CollectionExecutionStatus> repeated = execute(executor);

        assertTrue(repeated.isEmpty());
        CollectionBatch batchAfterRetry = findBatch();
        assertAll(
                () -> assertEquals(completedBatch.getId(), batchAfterRetry.getId()),
                () -> assertEquals(completedBatch.getStatus(), batchAfterRetry.getStatus()),
                () -> assertEquals(completedBatch.getStartedAt(), batchAfterRetry.getStartedAt()),
                () -> assertEquals(completedBatch.getCompletedAt(), batchAfterRetry.getCompletedAt()),
                () -> assertEquals(completedAtJob.getCompletedAt(),
                        findJob(JobDefinition.AT_PUBLIC_API).getCompletedAt()),
                () -> assertEquals(completedKmiJob.getCompletedAt(),
                        findJob(JobDefinition.KMI_PUBLIC_API).getCompletedAt())
        );
        assertEquals(2, executionCount.get());
        assertEquals(2, jobRepository.findAllByBatch_Id(batchAfterRetry.getId()).size());
    }

    @Test
    void JobExecutor_실행_구간에는_DB_트랜잭션이_존재하지_않는다() {
        // given
        AtomicInteger executionCount = new AtomicInteger();

        CollectionJobExecutor executor = (jobId, definition, scheduledAt) -> {
            assertFalse(
                    TransactionSynchronizationManager.isActualTransactionActive(),
                    "JobExecutor must run outside a DB transaction");

            CollectionJob job = jobRepository.findById(jobId).orElseThrow();

            assertEquals(CollectionExecutionStatus.RUNNING, job.getStatus());

            executionCount.incrementAndGet();

            return JobExecutionOutcome.succeeded();
        };

        // when
        Optional<CollectionExecutionStatus> result = execute(executor);

        // then
        assertEquals(Optional.of(CollectionExecutionStatus.SUCCEEDED), result);

        assertEquals(2, executionCount.get());

        assertCompletedBatch(CollectionExecutionStatus.SUCCEEDED);
    }

    @Test
    void 상위_트랜잭션이_존재하면_Orchestrator_실행을_거부한다() {
        // given
        TransactionTemplate template = new TransactionTemplate(transactionManager);

        AtomicInteger executionCount = new AtomicInteger();

        CollectionJobExecutor executor = (jobId, definition, scheduledAt) -> {
            executionCount.incrementAndGet();
            return JobExecutionOutcome.succeeded();
        };

        // when & then
        assertThrows(
                IllegalTransactionStateException.class,
                () -> template.executeWithoutResult(status -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    execute(executor);
                })
        );

        assertTrue(batchRepository.findByExecutionKey(BATCH_KEY).isEmpty());

        assertEquals(0, executionCount.get());
    }

    @Test
    void Batch_취소_이후_Job_완료_요청은_거부한다() {
        // given
        CollectionJobExecutor executor = (jobId, definition, scheduledAt) -> {
            UUID batchId = findBatch().getId();

            batchService.cancel(batchId, Instant.now());

            // 취소 이후 성공 응답이 도착했다고 가정
            return JobExecutionOutcome.succeeded();
        };

        // when
        CompletionException exception = assertThrows(
                CompletionException.class,
                () -> orchestrator.execute(
                        SCHEDULED_AT,
                        TARGET_KEYS,
                        List.of(JobDefinition.AT_PUBLIC_API),
                        executor
                )
        );

        // then
        assertInstanceOf(IllegalStateException.class, exception.getCause());

        CollectionBatch batch = findBatch();

        CollectionJob job = findJob(JobDefinition.AT_PUBLIC_API);

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.CANCELED,
                        batch.getStatus()
                ),
                () -> assertEquals(
                        CollectionExecutionStatus.CANCELED,
                        job.getStatus()
                ),
                () -> assertNotNull(batch.getCompletedAt()),
                () -> assertNotNull(job.getCompletedAt())
        );
    }

    @Test
    void Job_완료_저장에_실패하면_이전_커밋_상태를_보존한다() {
        // given
        CollectionJobExecutor executor = (jobId, definition, scheduledAt) ->
                JobExecutionOutcome.succeeded();

        withCheckConstraint(
                "collection_job",
                "it_reject_at_completion",
                """
                        scheduled_at <> TIMESTAMPTZ '2026-01-18 21:00:00+00'
                        OR dataset <> 'AT'
                        OR status <> 'SUCCEEDED'
                        """,
                () -> {
                    CompletionException exception = assertThrows(CompletionException.class, () -> execute(executor));

                    assertCheckViolation(exception, "it_reject_at_completion");
                }
        );

        // then
        CollectionBatch batch = findBatch();

        CollectionJob atJob = findJob(JobDefinition.AT_PUBLIC_API);

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.RUNNING,
                        batch.getStatus()
                ),
                () -> assertNull(batch.getCompletedAt()),
                () -> assertEquals(
                        CollectionExecutionStatus.RUNNING,
                        atJob.getStatus()
                ),
                () -> assertNotNull(atJob.getStartedAt()),
                () -> assertNull(atJob.getCompletedAt())
        );

        assertCompletedJob(
                JobDefinition.KMI_PUBLIC_API,
                CollectionExecutionStatus.SUCCEEDED,
                null
        );
    }

    @Test
    void Batch_완료_저장에_실패하면_Job의_종료_결과를_보존한다() {
        // given
        CollectionJobExecutor executor = (jobId, definition, scheduledAt) -> JobExecutionOutcome.succeeded();

        withCheckConstraint(
                "collection_batch",
                "it_reject_batch_completion",
                """
                        scheduled_at <> TIMESTAMPTZ '2026-01-18 21:00:00+00'
                        OR status <> 'SUCCEEDED'
                        """,
                () -> {
                    RuntimeException exception = assertThrows(RuntimeException.class, () -> execute(executor));

                    assertCheckViolation(exception, "it_reject_batch_completion");
                }
        );

        // then
        assertCompletedJob(
                JobDefinition.AT_PUBLIC_API,
                CollectionExecutionStatus.SUCCEEDED,
                null
        );

        assertCompletedJob(
                JobDefinition.KMI_PUBLIC_API,
                CollectionExecutionStatus.SUCCEEDED,
                null
        );

        CollectionBatch batch = findBatch();

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.RUNNING,
                        batch.getStatus()
                ),
                () -> assertNotNull(batch.getStartedAt()),
                () -> assertNull(batch.getCompletedAt())
        );
    }

    @Test
    void Scheduler_호출시_예정_회차의_Batch를_생성하고_완료한다() {
        // given
        Clock clock = Clock.fixed(SCHEDULED_AT.plusSeconds(30), ZoneOffset.UTC);

        CollectionScheduler scheduler =
                new CollectionScheduler(
                        orchestrator,
                        scheduledAt -> new CollectionExecutionPlan(
                                TARGET_KEYS,
                                DEFINITIONS
                        ),
                        (jobId, definition, scheduledAt) -> JobExecutionOutcome.succeeded(), clock,
                        "0 0 6 * * *",
                        "Asia/Seoul"
                );

        // when
        scheduler.execute();

        // then
        assertCompletedBatch(CollectionExecutionStatus.SUCCEEDED);

        assertCompletedJob(
                JobDefinition.AT_PUBLIC_API,
                CollectionExecutionStatus.SUCCEEDED,
                null
        );

        assertCompletedJob(
                JobDefinition.KMI_PUBLIC_API,
                CollectionExecutionStatus.SUCCEEDED,
                null
        );
    }

    @Test
    void 실행중인_Batch에_대한_중복_실행_요청을_거부한다()
            throws Exception {

        AtomicInteger executionCount = new AtomicInteger();

        CountDownLatch jobEntered = new CountDownLatch(1);
        CountDownLatch releaseJobs = new CountDownLatch(1);

        CollectionJobExecutor executor = (jobId, definition, scheduledAt) -> {
                    executionCount.incrementAndGet();
                    jobEntered.countDown();

                    try {
                        if (!releaseJobs.await(30, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Job release timeout");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();

                        throw new IllegalStateException("Job interrupted", e);
                    }

                    return JobExecutionOutcome.succeeded();
                };

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {

            Future<Optional<CollectionExecutionStatus>> first = pool.submit(() -> execute(executor));

            try {
                assertTrue(jobEntered.await(10, TimeUnit.SECONDS), "First batch did not start");

                // 첫 번째 Batch가 실제 실행 중인지 확인
                assertEquals(CollectionExecutionStatus.RUNNING, findBatch().getStatus());

                // 첫 번째 Batch가 종료되기 전에 중복 요청
                Future<Optional<CollectionExecutionStatus>> second = pool.submit(() -> execute(executor));

                assertEquals(Optional.empty(), second.get(10, TimeUnit.SECONDS));

                assertEquals(CollectionExecutionStatus.RUNNING, findBatch().getStatus());

                assertFalse(first.isDone());

            } finally {
                releaseJobs.countDown();
            }

            assertEquals(Optional.of(CollectionExecutionStatus.SUCCEEDED), first.get(20, TimeUnit.SECONDS));
        }

        assertEquals(2, executionCount.get());

        assertCompletedBatch(CollectionExecutionStatus.SUCCEEDED);

        assertEquals(
                2,
                jobRepository.findAllByBatch_Id(
                        findBatch().getId()
                ).size()
        );
    }
}
