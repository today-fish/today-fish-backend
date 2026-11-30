package com.todayfish.backend.collection;

import com.todayfish.backend.collection.batch.CollectionBatchRepository;
import com.todayfish.backend.collection.job.CollectionJobRepository;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.config.TestcontainersConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.IntUnaryOperator;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class CollectionConcurrencyTest {

    @Autowired
    private CollectionBatchRepository batchRepository;

    @Autowired
    private CollectionJobRepository jobRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private TransactionTemplate transactionTemplate;
    private String keyPrefix;

    private static final int THREAD_COUNT = 5;
    private static final Instant SCHEDULED_AT =
            Instant.parse("2026-11-28T00:00:00Z");

    private static final Instant STARTED_AT =
            SCHEDULED_AT.plusSeconds(1);

    private static final String TARGET_KEYS_JSON =
            """
                    ["key-1", "key-2"]
                    """;

    @BeforeEach
    void setUp() {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(
                TransactionDefinition.ISOLATION_READ_COMMITTED
        );

        transactionTemplate.setTimeout(30);
        keyPrefix = "concurrency-" + UUID.randomUUID() + "-";
    }

    @AfterEach
    void tearDown() {
        transactionTemplate.executeWithoutResult(status -> {
            jdbcTemplate.update("""
                    DELETE FROM collection_job
                    WHERE execution_key LIKE ?
                    """, keyPrefix + "%");

            jdbcTemplate.update("""
                    DELETE FROM collection_batch
                    WHERE execution_key LIKE ?
                    """, keyPrefix + "%");
        });
    }

    private List<Integer> executeConcurrently(
            IntUnaryOperator operation
    ) throws Exception {

        ExecutorService executor = Executors.newFixedThreadPool(THREAD_COUNT);

        CountDownLatch ready = new CountDownLatch(THREAD_COUNT);

        CountDownLatch start = new CountDownLatch(1);

        List<Future<Integer>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < THREAD_COUNT; i++) {
                int workerIndex = i;

                futures.add(executor.submit(() ->
                        transactionTemplate.execute(status -> {

                            jdbcTemplate.execute("""
                                    SET LOCAL statement_timeout = '10s'
                                    """);

                            ready.countDown();
                            awaitLatch(start);

                            return operation.applyAsInt(workerIndex);
                        })
                ));
            }

            assertTrue(
                    ready.await(10, TimeUnit.SECONDS),
                    "Worker 준비 시간 초과"
            );

            start.countDown();

            List<Integer> results = new ArrayList<>();

            for (Future<Integer> future : futures) {
                results.add(
                        future.get(20, TimeUnit.SECONDS)
                );
            }

            return results;

        } finally {
            start.countDown();
            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(15, TimeUnit.SECONDS),
                    "Executor 종료 시간 초과"
            );
        }
    }

    private void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Latch 대기 시간 초과");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Worker 실행 중단", e);
        }
    }

    private int assertSingleWinner(List<Integer> results) {
        assertEquals(THREAD_COUNT, results.size());

        assertEquals(
                1,
                Collections.frequency(results, 1)
        );

        assertEquals(
                THREAD_COUNT - 1,
                Collections.frequency(results, 0)
        );

        return results.indexOf(1);
    }

    private UUID createPendingBatch() {
        UUID id = UUID.randomUUID();

        transactionTemplate.executeWithoutResult(status ->
                assertEquals(
                        1,
                        batchRepository.insertIfAbsent(
                                id,
                                keyPrefix + id,
                                SCHEDULED_AT
                        )
                )
        );

        return id;
    }

    private UUID createRunningBatch() {
        UUID id = createPendingBatch();

        transactionTemplate.executeWithoutResult(status ->
                assertEquals(
                        1,
                        batchRepository.tryStart(
                                id,
                                STARTED_AT,
                                TARGET_KEYS_JSON
                        )
                )
        );

        return id;
    }

    private UUID createPendingJob(UUID batchId) {
        UUID id = UUID.randomUUID();

        transactionTemplate.executeWithoutResult(status ->
                assertEquals(
                        1,
                        jobRepository.insertIfAbsent(
                                id,
                                batchId,
                                keyPrefix + id,
                                "PUBLIC_API",
                                "AT",
                                "AT",
                                SCHEDULED_AT
                        )
                )
        );

        return id;
    }

    @Test
    void 동일한_실행_키로_Batch를_동시에_생성하면_하나만_생성된다()
            throws Exception {

        // given
        String executionKey = keyPrefix + "batch";

        List<UUID> ids = IntStream.range(0, THREAD_COUNT)
                .mapToObj(index -> UUID.randomUUID())
                .toList();

        // when
        List<Integer> results = executeConcurrently(index ->
                batchRepository.insertIfAbsent(
                        ids.get(index),
                        executionKey,
                        SCHEDULED_AT.plusSeconds(index)
                )
        );

        // then
        int winner = assertSingleWinner(results);

        var actual = batchRepository.findByExecutionKey(executionKey)
                .orElseThrow();

        assertAll(
                () -> assertEquals(ids.get(winner), actual.getId()),
                () -> assertEquals(
                        SCHEDULED_AT.plusSeconds(winner),
                        actual.getScheduledAt()
                ),
                () -> assertEquals(
                        CollectionExecutionStatus.PENDING,
                        actual.getStatus()
                )
        );

        assertEquals(
                1L,
                jdbcTemplate.queryForObject("""
                    SELECT COUNT(*)
                    FROM collection_batch
                    WHERE execution_key = ?
                    """, Long.class, executionKey)
        );
    }

    @Test
    void 동일한_실행_키로_Job을_동시에_생성하면_하나만_생성된다()
            throws Exception {

        // given
        UUID batchId = createRunningBatch();
        String executionKey = keyPrefix + "job";

        List<UUID> ids = IntStream.range(0, THREAD_COUNT)
                .mapToObj(index -> UUID.randomUUID())
                .toList();

        // when
        List<Integer> results = executeConcurrently(index ->
                jobRepository.insertIfAbsent(
                        ids.get(index),
                        batchId,
                        executionKey,
                        "PUBLIC_API",
                        "AT",
                        "AT",
                        SCHEDULED_AT.plusSeconds(index)
                )
        );

        // then
        int winner = assertSingleWinner(results);

        transactionTemplate.executeWithoutResult(status -> {
            var actual = jobRepository.findByExecutionKey(executionKey)
                    .orElseThrow();

            assertAll(
                    () -> assertEquals(ids.get(winner), actual.getId()),
                    () -> assertEquals(batchId, actual.getBatch().getId()),
                    () -> assertEquals(
                            SCHEDULED_AT.plusSeconds(winner),
                            actual.getScheduledAt()
                    ),
                    () -> assertEquals(
                            CollectionExecutionStatus.PENDING,
                            actual.getStatus()
                    )
            );
        });

        assertEquals(
                1L,
                jdbcTemplate.queryForObject("""
                    SELECT COUNT(*)
                    FROM collection_job
                    WHERE execution_key = ?
                    """, Long.class, executionKey)
        );
    }

    @Test
    void 동일한_Batch의_실행권을_동시에_요청하면_하나만_획득한다()
            throws Exception {

        // given
        UUID id = createPendingBatch();

        // when
        List<Integer> results = executeConcurrently(index ->
                batchRepository.tryStart(
                        id,
                        STARTED_AT.plusSeconds(index),
                        "[\"key-" + index + "\"]"
                )
        );

        // then
        int winner = assertSingleWinner(results);

        var actual = batchRepository.findById(id)
                .orElseThrow();

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.RUNNING,
                        actual.getStatus()
                ),
                () -> assertEquals(
                        STARTED_AT.plusSeconds(winner),
                        actual.getStartedAt()
                ),
                () -> assertEquals(
                        List.of("key-" + winner),
                        actual.getTargetInsightKeys()
                ),
                () -> assertNull(actual.getCompletedAt())
        );
    }

    @Test
    void 동일한_Job의_실행권을_동시에_요청하면_하나만_획득한다()
            throws Exception {

        // given
        UUID batchId = createRunningBatch();
        UUID jobId = createPendingJob(batchId);

        // when
        List<Integer> results = executeConcurrently(index ->
                jobRepository.tryStart(
                        jobId,
                        STARTED_AT.plusSeconds(index)
                )
        );

        // then
        int winner = assertSingleWinner(results);

        var actual = jobRepository.findById(jobId)
                .orElseThrow();

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.RUNNING,
                        actual.getStatus()
                ),
                () -> assertEquals(
                        STARTED_AT.plusSeconds(winner),
                        actual.getStartedAt()
                ),
                () -> assertNull(actual.getCompletedAt()),
                () -> assertNull(actual.getErrorCode())
        );
    }

    @Test
    void 실행권_획득을_롤백하면_다시_획득할_수_있다() {
        // given
        UUID batchId = createPendingBatch();
        UUID jobId = createPendingJob(batchId);

        // when
        transactionTemplate.executeWithoutResult(status -> {
            assertEquals(
                    1,
                    batchRepository.tryStart(
                            batchId,
                            STARTED_AT,
                            TARGET_KEYS_JSON
                    )
            );

            assertEquals(
                    1,
                    jobRepository.tryStart(jobId, STARTED_AT)
            );

            status.setRollbackOnly();
        });

        // then
        var batch = batchRepository.findById(batchId)
                .orElseThrow();

        var job = jobRepository.findById(jobId)
                .orElseThrow();

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.PENDING,
                        batch.getStatus()
                ),
                () -> assertEquals(
                        CollectionExecutionStatus.PENDING,
                        job.getStatus()
                ),
                () -> assertNull(batch.getStartedAt()),
                () -> assertNull(batch.getTargetInsightKeys()),
                () -> assertNull(job.getStartedAt())
        );

        // 재획득 검증
        transactionTemplate.executeWithoutResult(status -> {
            assertEquals(
                    1,
                    batchRepository.tryStart(
                            batchId,
                            STARTED_AT,
                            TARGET_KEYS_JSON
                    )
            );

            assertEquals(
                    1,
                    jobRepository.tryStart(jobId, STARTED_AT)
            );
        });

        assertEquals(
                CollectionExecutionStatus.RUNNING,
                batchRepository.findById(batchId)
                        .orElseThrow()
                        .getStatus()
        );

        assertEquals(
                CollectionExecutionStatus.RUNNING,
                jobRepository.findById(jobId)
                        .orElseThrow()
                        .getStatus()
        );
    }
}
