package com.todayfish.backend.collection.job;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.batch.CollectionBatchRepository;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.collection.model.CollectionType;
import com.todayfish.backend.collection.publicapi.model.Dataset;
import com.todayfish.backend.collection.publicapi.model.Provider;
import com.todayfish.backend.config.TestcontainersConfig;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
class CollectionJobRepositoryTest {
    @Autowired
    private CollectionBatchRepository batchRepository;
    @Autowired
    private CollectionJobRepository repository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final Instant SCHEDULED_AT =
            Instant.parse("2026-11-28T00:00:00Z");

    private static final Instant STARTED_AT =
            SCHEDULED_AT.plusSeconds(1);

    private static final Instant COMPLETED_AT =
            STARTED_AT.plusSeconds(10);

    private CollectionBatch createRunningBatch() {
        CollectionBatch batch = CollectionBatch.create("batch-test-" + UUID.randomUUID(), SCHEDULED_AT);
        batch.start(SCHEDULED_AT, List.of("key-1"));
        return batchRepository.saveAndFlush(batch);
    }

    private UUID createPendingJob(UUID batchId) {
        UUID id = UUID.randomUUID();
        int affectRows = repository.insertIfAbsent(id,
                batchId,
                "job-test-" + id,
                CollectionType.PUBLIC_API.name(),
                Provider.AT.name(),
                Dataset.AT.name(),
                SCHEDULED_AT
        );

        assertEquals(1, affectRows);
        return id;
    }

    @Test
    void Job을_저장하고_실행_키로_조회한다() {
        // given
        CollectionBatch batch = createRunningBatch();
        String executionKey = "job-test-001";

        CollectionJob job = CollectionJob.create(
                batch,
                executionKey,
                CollectionType.PUBLIC_API,
                Provider.AT,
                Dataset.AT,
                SCHEDULED_AT
        );

        // when
        repository.saveAndFlush(job);
        entityManager.clear();

        CollectionJob actual = repository.findByExecutionKey(executionKey).orElseThrow();

        // then
        assertAll(
                () -> assertNotNull(job.getId()),
                () -> assertNotSame(job, actual),
                () -> assertEquals(job.getId(), actual.getId()),
                () -> assertEquals(batch.getId(), actual.getBatch().getId()),
                () -> assertEquals(executionKey, actual.getExecutionKey()),
                () -> assertEquals(CollectionType.PUBLIC_API, actual.getCollectionType()),
                () -> assertEquals(Provider.AT, actual.getProvider()),
                () -> assertEquals(Dataset.AT, actual.getDataset()),
                () -> assertEquals(SCHEDULED_AT, actual.getScheduledAt()),
                () -> assertEquals(CollectionExecutionStatus.PENDING, actual.getStatus()),
                () -> assertNull(actual.getStartedAt()),
                () -> assertNull(actual.getCompletedAt()),
                () -> assertNull(actual.getErrorCode())
        );
    }

    @Test
    void 존재하지_않는_실행_키를_조회하면_빈_Optional을_반환한다() {
        assertTrue(
                repository.findByExecutionKey("non-existent-key").isEmpty()
        );
    }

    @Test
    void 배치_ID로_조회하면_해당_배치의_Job만_반환한다() {
        // given
        CollectionBatch batch1 = createRunningBatch();
        CollectionBatch batch2 = createRunningBatch();

        UUID job1 = createPendingJob(batch1.getId());
        UUID job2 = createPendingJob(batch1.getId());
        UUID job3 = createPendingJob(batch2.getId());

        entityManager.clear();

        // when
        List<CollectionJob> jobs = repository.findAllByBatch_Id(batch1.getId());
        List<UUID> jobIds = jobs.stream().map(CollectionJob::getId).toList();

        // then
        assertAll(
                () -> assertEquals(2, jobs.size()),
                () -> assertTrue(jobIds.contains(job1)),
                () -> assertTrue(jobIds.contains(job2)),
                () -> assertFalse(jobIds.contains(job3))
        );
    }

    @Test
    void Job이_없는_배치_ID로_조회하면_빈_목록을_반환한다() {
        CollectionBatch batch = createRunningBatch();

        assertTrue(repository.findAllByBatch_Id(batch.getId()).isEmpty());
    }

    @Test
    void 실행_키가_존재하지_않으면_Job을_생성한다() {
        // given
        CollectionBatch batch = createRunningBatch();
        UUID id = UUID.randomUUID();
        String executionKey = "job-test-002";

        // when
        int affectedRows = repository.insertIfAbsent(
                id,
                batch.getId(),
                executionKey,
                CollectionType.PUBLIC_API.name(),
                Provider.AT.name(),
                Dataset.AT.name(),
                SCHEDULED_AT
        );
        entityManager.clear();

        // then
        assertEquals(1, affectedRows);

        CollectionJob actual = repository.findByExecutionKey(executionKey).orElseThrow();

        assertAll(
                () -> assertEquals(id, actual.getId()),
                () -> assertEquals(batch.getId(), actual.getBatch().getId()),
                () -> assertEquals(executionKey, actual.getExecutionKey()),
                () -> assertEquals(CollectionType.PUBLIC_API, actual.getCollectionType()),
                () -> assertEquals(Provider.AT, actual.getProvider()),
                () -> assertEquals(Dataset.AT, actual.getDataset()),
                () -> assertEquals(SCHEDULED_AT, actual.getScheduledAt()),
                () -> assertEquals(CollectionExecutionStatus.PENDING, actual.getStatus()),
                () -> assertNull(actual.getStartedAt()),
                () -> assertNull(actual.getCompletedAt()),
                () -> assertNull(actual.getErrorCode())
        );
    }

    @Test
    void 동일한_실행_키로_생성하면_기존_Job을_유지한다() {
        // given
        CollectionBatch batch1 = createRunningBatch();
        CollectionBatch batch2 = createRunningBatch();

        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();

        String executionKey = "job-test-003";

        int firstResult = repository.insertIfAbsent(
                firstId,
                batch1.getId(),
                executionKey,
                CollectionType.PUBLIC_API.name(),
                Provider.AT.name(),
                Dataset.AT.name(),
                SCHEDULED_AT
        );

        // when
        int secondResult = repository.insertIfAbsent(
                secondId,
                batch2.getId(),
                executionKey,
                CollectionType.PUBLIC_API.name(),
                Provider.AT.name(),
                Dataset.AT.name(),
                SCHEDULED_AT.plusSeconds(60)
        );

        entityManager.clear();

        // then
        assertEquals(1, firstResult);
        assertEquals(0, secondResult);

        CollectionJob actual =
                repository.findByExecutionKey(executionKey)
                        .orElseThrow();

        assertAll(
                () -> assertEquals(firstId, actual.getId()),
                () -> assertEquals(batch1.getId(), actual.getBatch().getId()),
                () -> assertEquals(SCHEDULED_AT, actual.getScheduledAt()),
                () -> assertEquals(CollectionExecutionStatus.PENDING, actual.getStatus()),
                () -> assertFalse(repository.existsById(secondId))
        );
    }

    @Test
    void JPA로_저장한_Job과_같은_실행_키는_다시_생성하지_않는다() {
        CollectionBatch batch = createRunningBatch();
        String executionKey = "job-jpa-duplicate";
        CollectionJob saved = repository.saveAndFlush(CollectionJob.create(
                batch, executionKey, CollectionType.PUBLIC_API, Provider.AT, Dataset.AT, SCHEDULED_AT));
        UUID duplicateId = UUID.randomUUID();

        int affectedRows = repository.insertIfAbsent(
                duplicateId, batch.getId(), executionKey,
                CollectionType.PUBLIC_API.name(), Provider.AT.name(), Dataset.AT.name(),
                SCHEDULED_AT.plusSeconds(60));
        entityManager.clear();

        CollectionJob actual = repository.findByExecutionKey(executionKey).orElseThrow();
        assertAll(
                () -> assertEquals(0, affectedRows),
                () -> assertEquals(saved.getId(), actual.getId()),
                () -> assertEquals(SCHEDULED_AT, actual.getScheduledAt()),
                () -> assertFalse(repository.existsById(duplicateId))
        );
    }

    @Test
    void 종료된_Job과_같은_실행_키로_등록해도_결과를_유지한다() {
        CollectionBatch batch = createRunningBatch();
        String executionKey = "job-completed-duplicate";
        UUID originalId = UUID.randomUUID();
        assertEquals(1, repository.insertIfAbsent(
                originalId, batch.getId(), executionKey,
                CollectionType.PUBLIC_API.name(), Provider.AT.name(), Dataset.AT.name(), SCHEDULED_AT));
        assertEquals(1, repository.tryStart(originalId, STARTED_AT));
        CollectionJob completed = repository.findById(originalId).orElseThrow();
        completed.complete(COMPLETED_AT, CollectionExecutionStatus.FAILED, "ORIGINAL_ERROR");
        entityManager.flush();
        entityManager.clear();

        UUID duplicateId = UUID.randomUUID();
        int affectedRows = repository.insertIfAbsent(
                duplicateId, batch.getId(), executionKey,
                CollectionType.PUBLIC_API.name(), Provider.AT.name(), Dataset.AT.name(),
                SCHEDULED_AT.plusSeconds(60));
        entityManager.clear();

        CollectionJob actual = repository.findByExecutionKey(executionKey).orElseThrow();
        assertAll(
                () -> assertEquals(0, affectedRows),
                () -> assertEquals(originalId, actual.getId()),
                () -> assertEquals(batch.getId(), actual.getBatch().getId()),
                () -> assertEquals(CollectionExecutionStatus.FAILED, actual.getStatus()),
                () -> assertEquals(STARTED_AT, actual.getStartedAt()),
                () -> assertEquals(COMPLETED_AT, actual.getCompletedAt()),
                () -> assertEquals("ORIGINAL_ERROR", actual.getErrorCode()),
                () -> assertFalse(repository.existsById(duplicateId))
        );
    }

    @Test
    void 중복_실행_키로_등록해도_기존_작업_조건을_유지한다() {
        CollectionBatch firstBatch = createRunningBatch();
        CollectionBatch secondBatch = createRunningBatch();
        String executionKey = "job-condition-duplicate";
        UUID originalId = UUID.randomUUID();
        assertEquals(1, repository.insertIfAbsent(
                originalId, firstBatch.getId(), executionKey,
                CollectionType.PUBLIC_API.name(), Provider.AT.name(), Dataset.AT.name(), SCHEDULED_AT));

        int affectedRows = repository.insertIfAbsent(
                UUID.randomUUID(), secondBatch.getId(), executionKey,
                CollectionType.NEWS.name(), Provider.KMI.name(), Dataset.KMI.name(),
                SCHEDULED_AT.plusSeconds(60));
        entityManager.clear();

        CollectionJob actual = repository.findByExecutionKey(executionKey).orElseThrow();
        assertAll(
                () -> assertEquals(0, affectedRows),
                () -> assertEquals(originalId, actual.getId()),
                () -> assertEquals(firstBatch.getId(), actual.getBatch().getId()),
                () -> assertEquals(CollectionType.PUBLIC_API, actual.getCollectionType()),
                () -> assertEquals(Provider.AT, actual.getProvider()),
                () -> assertEquals(Dataset.AT, actual.getDataset()),
                () -> assertEquals(SCHEDULED_AT, actual.getScheduledAt())
        );
    }

    @Test
    void 대기_중인_Job의_실행권을_획득한다() {
        // given
        CollectionBatch batch = createRunningBatch();
        UUID id = createPendingJob(batch.getId());

        CollectionJob before =
                repository.findById(id).orElseThrow();

        // when
        int affectedRows = repository.tryStart(
                id,
                STARTED_AT
        );

        // then
        assertEquals(1, affectedRows);

        assertEquals(
                CollectionExecutionStatus.PENDING,
                before.getStatus()
        );

        CollectionJob actual =
                repository.findById(id).orElseThrow();

        assertAll(
                () -> assertNotSame(before, actual),
                () -> assertEquals(CollectionExecutionStatus.RUNNING, actual.getStatus()),
                () -> assertEquals(STARTED_AT, actual.getStartedAt()),
                () -> assertNull(actual.getCompletedAt()),
                () -> assertNull(actual.getErrorCode())
        );
    }

    @Test
    void 실행_중인_Job의_실행권을_다시_획득할_수_없다() {
        // given
        CollectionBatch batch = createRunningBatch();
        UUID id = createPendingJob(batch.getId());

        int firstResult = repository.tryStart(
                id,
                STARTED_AT
        );

        // when
        int secondResult = repository.tryStart(
                id,
                STARTED_AT.plusSeconds(60)
        );

        // then
        assertEquals(1, firstResult);
        assertEquals(0, secondResult);

        CollectionJob actual =
                repository.findById(id).orElseThrow();

        assertAll(
                () -> assertEquals(CollectionExecutionStatus.RUNNING, actual.getStatus()),
                () -> assertEquals(STARTED_AT, actual.getStartedAt())
        );
    }

    @Test
    void 존재하지_않는_Job의_실행권을_획득할_수_없다() {
        int affectedRows = repository.tryStart(
                UUID.randomUUID(),
                STARTED_AT
        );

        assertEquals(0, affectedRows);
    }

    @ParameterizedTest
    @EnumSource(
            value = CollectionExecutionStatus.class,
            names = {
                    "SUCCEEDED",
                    "PARTIAL_SUCCESS",
                    "FAILED",
                    "CANCELED"
            }
    )
    void 종료된_Job의_실행권을_획득할_수_없다(
            CollectionExecutionStatus status
    ) {
        // given
        CollectionBatch batch = createRunningBatch();
        UUID id = createPendingJob(batch.getId());

        assertEquals(
                1,
                repository.tryStart(id, STARTED_AT)
        );

        CollectionJob job =
                repository.findById(id).orElseThrow();

        if (status == CollectionExecutionStatus.CANCELED) {
            job.cancel(COMPLETED_AT);
        } else {
            job.complete(
                    COMPLETED_AT,
                    status,
                    status == CollectionExecutionStatus.SUCCEEDED
                            ? null
                            : "TEST_ERROR"
            );
        }

        String originalErrorCode = job.getErrorCode();

        entityManager.flush();
        entityManager.clear();

        // when
        int affectedRows = repository.tryStart(
                id,
                COMPLETED_AT.plusSeconds(1)
        );

        // then
        assertEquals(0, affectedRows);

        CollectionJob actual =
                repository.findById(id).orElseThrow();

        assertAll(
                () -> assertEquals(status, actual.getStatus()),
                () -> assertEquals(STARTED_AT, actual.getStartedAt()),
                () -> assertEquals(COMPLETED_AT, actual.getCompletedAt()),
                () -> assertEquals(originalErrorCode, actual.getErrorCode())
        );
    }

    @Test
    void 존재하지_않는_Batch를_참조하면_DB에서_거부한다() {
        // given
        UUID id = UUID.randomUUID();
        UUID nonExistentBatchId = UUID.randomUUID();

        // when & then
        assertThrows(
                DataIntegrityViolationException.class,
                () -> repository.insertIfAbsent(
                        id,
                        nonExistentBatchId,
                        "invalid-batch-job",
                        CollectionType.PUBLIC_API.name(),
                        Provider.AT.name(),
                        Dataset.AT.name(),
                        SCHEDULED_AT
                )
        );
    }

    @Test
    void 유효하지_않은_실행_상태는_DB에서_거부한다() {
        // given
        CollectionBatch batch = createRunningBatch();
        UUID id = createPendingJob(batch.getId());

        // when & then
        assertThrows(
                DataIntegrityViolationException.class,
                () -> jdbcTemplate.update("""
                        UPDATE collection_job
                        SET status = 'INVALID_STATUS'
                        WHERE id = ?
                        """, id)
        );
    }
}
