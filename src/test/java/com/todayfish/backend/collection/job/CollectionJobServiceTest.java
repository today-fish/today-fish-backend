package com.todayfish.backend.collection.job;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.batch.CollectionBatchRepository;
import com.todayfish.backend.collection.batch.CollectionBatchService;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.collection.model.CollectionSchedule;
import com.todayfish.backend.collection.model.ExecutionPurpose;
import com.todayfish.backend.collection.model.JobDefinition;
import com.todayfish.backend.config.TestcontainersConfig;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
@Import({
        TestcontainersConfig.class,
        CollectionBatchService.class,
        CollectionJobService.class
})
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CollectionJobServiceTest {

    @Autowired
    private CollectionBatchService batchService;

    @Autowired
    private CollectionJobService jobService;

    @Autowired
    private CollectionBatchRepository batchRepository;

    @Autowired
    private CollectionJobRepository jobRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final AtomicLong NEXT_DAY = new AtomicLong();

    private final Instant scheduledAt = Instant.parse("2026-11-29T21:00:00Z")
            .plusSeconds(NEXT_DAY.getAndIncrement() * 86_400);
    private final Instant startedAt = scheduledAt.plusSeconds(1);
    private final Instant completedAt = startedAt.plusSeconds(10);

    private final Set<UUID> createdBatchIds =
            new HashSet<>();

    @AfterEach
    void tearDown() {
        for (UUID batchId : createdBatchIds) {
            jdbcTemplate.update("""
                    DELETE FROM collection_job
                    WHERE batch_id = ?
                    """, batchId);

            jdbcTemplate.update("""
                    DELETE FROM collection_batch
                    WHERE id = ?
                    """, batchId);
        }
    }

    private UUID createBatch(Instant scheduledAt) {
        UUID id = batchService.getOrCreate(
                CollectionSchedule.DAILY_COLLECTION,
                scheduledAt,
                ExecutionPurpose.REGULAR
        );

        createdBatchIds.add(id);
        return id;
    }

    private UUID createRunningBatch() {
        UUID id = createBatch(scheduledAt);

        assertTrue(batchService.tryStart(
                id,
                startedAt,
                List.of("key-1")
        ));

        return id;
    }

    private UUID createJob(UUID batchId) {
        return jobService.getOrCreate(
                batchId,
                JobDefinition.AT_PUBLIC_API
        );
    }

    private UUID createRunningJob(UUID batchId) {
        UUID jobId = createJob(batchId);

        assertTrue(
                jobService.tryStart(batchId, jobId, startedAt)
        );

        return jobId;
    }

    private CollectionJob findJob(UUID jobId) {
        return jobRepository.findById(jobId).orElseThrow();
    }

    private CollectionBatch findBatch(UUID batchId) {
        return batchRepository.findById(batchId).orElseThrow();
    }

    @ParameterizedTest
    @EnumSource(JobDefinition.class)
    void JobDefinition에_따라_Job을_생성한다(
            JobDefinition definition
    ) {
        UUID batchId = createRunningBatch();

        UUID jobId = jobService.getOrCreate(
                batchId,
                definition
        );

        CollectionJob job = findJob(jobId);

        assertAll(
                () -> assertEquals(jobId, job.getId()),
                () -> assertEquals(
                        definition.getCollectionType(),
                        job.getCollectionType()
                ),
                () -> assertEquals(
                        definition.getProvider(),
                        job.getProvider()
                ),
                () -> assertEquals(
                        definition.getDataset(),
                        job.getDataset()
                ),
                () -> assertEquals(
                        scheduledAt,
                        job.getScheduledAt()
                ),
                () -> assertEquals(
                        CollectionExecutionStatus.PENDING,
                        job.getStatus()
                )
        );
    }

    @Test
    void 동일한_작업_정의의_Job은_중복_생성하지_않는다() {
        UUID batchId = createRunningBatch();

        UUID firstId = createJob(batchId);
        UUID secondId = createJob(batchId);

        assertEquals(firstId, secondId);

        assertEquals(
                1,
                jobRepository.findAllByBatch_Id(batchId).size()
        );
    }

    @Test
    void 서로_다른_작업_정의는_별도의_Job을_생성한다() {
        UUID batchId = createRunningBatch();

        UUID atJobId = jobService.getOrCreate(
                batchId,
                JobDefinition.AT_PUBLIC_API
        );

        UUID kmiJobId = jobService.getOrCreate(
                batchId,
                JobDefinition.KMI_PUBLIC_API
        );

        assertNotEquals(atJobId, kmiJobId);

        assertEquals(
                2,
                jobRepository.findAllByBatch_Id(batchId).size()
        );
    }

    @Test
    void PENDING_Batch에서는_Job을_생성할_수_없다() {
        UUID batchId = createBatch(scheduledAt);

        assertThrows(
                IllegalStateException.class,
                () -> createJob(batchId)
        );

        assertTrue(
                jobRepository.findAllByBatch_Id(batchId).isEmpty()
        );
    }

    @Test
    void 다른_Batch에_속한_Job은_실행할_수_없다() {
        UUID batchId = createRunningBatch();
        UUID jobId = createJob(batchId);

        UUID otherBatchId = createBatch(
                scheduledAt.plusSeconds(86400)
        );

        assertTrue(
                batchService.tryStart(
                        otherBatchId,
                        startedAt.plusSeconds(86400),
                        List.of("key-2")
                )
        );

        assertFalse(
                jobService.tryStart(
                        otherBatchId,
                        jobId,
                        startedAt.plusSeconds(86400)
                )
        );

        assertEquals(
                CollectionExecutionStatus.PENDING,
                findJob(jobId).getStatus()
        );
    }

    @Test
    void Job의_실행권은_한_번만_획득할_수_있다() {
        UUID batchId = createRunningBatch();
        UUID jobId = createJob(batchId);

        assertTrue(
                jobService.tryStart(
                        batchId,
                        jobId,
                        startedAt
                )
        );

        assertFalse(
                jobService.tryStart(
                        batchId,
                        jobId,
                        startedAt.plusSeconds(60)
                )
        );

        CollectionJob job = findJob(jobId);

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.RUNNING,
                        job.getStatus()
                ),
                () -> assertEquals(
                        startedAt,
                        job.getStartedAt()
                )
        );
    }

    @ParameterizedTest
    @EnumSource(
            value = CollectionExecutionStatus.class,
            names = {
                    "SUCCEEDED",
                    "PARTIAL_SUCCESS",
                    "FAILED"
            }
    )
    void Job의_실행_결과를_저장한다(
            CollectionExecutionStatus result
    ) {
        UUID batchId = createRunningBatch();
        UUID jobId = createRunningJob(batchId);

        String errorCode =
                result == CollectionExecutionStatus.SUCCEEDED
                        ? null
                        : "TEST_ERROR";

        jobService.complete(
                batchId,
                jobId,
                completedAt,
                result,
                errorCode
        );

        CollectionJob job = findJob(jobId);

        assertAll(
                () -> assertEquals(result, job.getStatus()),
                () -> assertEquals(startedAt, job.getStartedAt()),
                () -> assertEquals(completedAt, job.getCompletedAt()),
                () -> assertEquals(errorCode, job.getErrorCode())
        );
    }

    @Test
    void 미완료_Job이_존재하면_Batch를_완료할_수_없다() {
        UUID batchId = createRunningBatch();
        createRunningJob(batchId);

        assertThrows(
                IllegalStateException.class,
                () -> batchService.complete(
                        batchId,
                        completedAt,
                        CollectionExecutionStatus.SUCCEEDED
                )
        );

        assertEquals(
                CollectionExecutionStatus.RUNNING,
                findBatch(batchId).getStatus()
        );
    }

    @Test
    void Batch를_취소하면_미종료_Job만_취소한다() {
        UUID batchId = createRunningBatch();

        UUID atJobId = createRunningJob(batchId);

        jobService.complete(
                batchId,
                atJobId,
                completedAt,
                CollectionExecutionStatus.SUCCEEDED,
                null
        );

        UUID kmiJobId = jobService.getOrCreate(
                batchId,
                JobDefinition.KMI_PUBLIC_API
        );

        Instant canceledAt = completedAt.plusSeconds(1);

        batchService.cancel(batchId, canceledAt);

        CollectionJob atJob = findJob(atJobId);
        CollectionJob kmiJob = findJob(kmiJobId);

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.CANCELED,
                        findBatch(batchId).getStatus()
                ),
                () -> assertEquals(
                        CollectionExecutionStatus.SUCCEEDED,
                        atJob.getStatus()
                ),
                () -> assertEquals(
                        completedAt,
                        atJob.getCompletedAt()
                ),
                () -> assertEquals(
                        CollectionExecutionStatus.CANCELED,
                        kmiJob.getStatus()
                ),
                () -> assertEquals(
                        canceledAt,
                        kmiJob.getCompletedAt()
                )
        );
    }

    @Test
    void Batch_취소_이후_Job_완료_요청은_거부한다() {
        UUID batchId = createRunningBatch();
        UUID jobId = createRunningJob(batchId);

        batchService.cancel(batchId, completedAt);

        assertThrows(
                IllegalStateException.class,
                () -> jobService.complete(
                        batchId,
                        jobId,
                        completedAt.plusSeconds(10),
                        CollectionExecutionStatus.SUCCEEDED,
                        null
                )
        );

        CollectionJob job = findJob(jobId);

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.CANCELED,
                        job.getStatus()
                ),
                () -> assertEquals(
                        completedAt,
                        job.getCompletedAt()
                )
        );
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class,
            names = {"SUCCEEDED", "PARTIAL_SUCCESS", "FAILED", "CANCELED"})
    void 종료된_Batch에는_Job을_생성할_수_없다(CollectionExecutionStatus result) {
        UUID batchId = createRunningBatch();
        if (result == CollectionExecutionStatus.CANCELED) {
            batchService.cancel(batchId, completedAt);
        } else {
            batchService.complete(batchId, completedAt, result);
        }

        assertThrows(IllegalStateException.class, () -> createJob(batchId));
        assertAll(
                () -> assertEquals(result, findBatch(batchId).getStatus()),
                () -> assertTrue(jobRepository.findAllByBatch_Id(batchId).isEmpty())
        );
    }

    @Test
    void 실행_중이_아닌_Batch에서는_Job_실행권을_획득하지_못한다() {
        UUID batchId = createRunningBatch();
        UUID jobId = createJob(batchId);
        batchService.cancel(batchId, completedAt);

        boolean acquired = jobService.tryStart(batchId, jobId, completedAt.plusSeconds(1));

        assertAll(
                () -> assertFalse(acquired),
                () -> assertEquals(CollectionExecutionStatus.CANCELED, findJob(jobId).getStatus()),
                () -> assertNull(findJob(jobId).getStartedAt()),
                () -> assertEquals(completedAt, findJob(jobId).getCompletedAt())
        );
    }

    @Test
    void 다른_Batch에_속한_Job은_완료하거나_취소할_수_없다() {
        UUID ownerBatchId = createRunningBatch();
        UUID jobId = createRunningJob(ownerBatchId);
        UUID otherBatchId = createBatch(scheduledAt.plusSeconds(86_400));
        assertTrue(batchService.tryStart(otherBatchId, startedAt.plusSeconds(86_400), List.of("key-2")));

        assertThrows(IllegalArgumentException.class,
                () -> jobService.complete(otherBatchId, jobId, completedAt,
                        CollectionExecutionStatus.SUCCEEDED, null));
        assertThrows(IllegalArgumentException.class,
                () -> jobService.cancel(otherBatchId, jobId, completedAt));

        CollectionJob job = findJob(jobId);
        assertAll(
                () -> assertEquals(CollectionExecutionStatus.RUNNING, job.getStatus()),
                () -> assertEquals(startedAt, job.getStartedAt()),
                () -> assertNull(job.getCompletedAt()),
                () -> assertEquals(CollectionExecutionStatus.RUNNING, findBatch(otherBatchId).getStatus())
        );
    }

    @Test
    void 완료된_Job은_다시_완료할_수_없다() {
        UUID batchId = createRunningBatch();
        UUID jobId = createRunningJob(batchId);
        jobService.complete(batchId, jobId, completedAt, CollectionExecutionStatus.FAILED, "FIRST_ERROR");

        assertThrows(IllegalStateException.class,
                () -> jobService.complete(batchId, jobId, completedAt.plusSeconds(1),
                        CollectionExecutionStatus.SUCCEEDED, "SECOND_ERROR"));

        CollectionJob job = findJob(jobId);
        assertAll(
                () -> assertEquals(CollectionExecutionStatus.FAILED, job.getStatus()),
                () -> assertEquals(completedAt, job.getCompletedAt()),
                () -> assertEquals("FIRST_ERROR", job.getErrorCode())
        );
    }

    @Test
    void Batch_취소에_실패하면_Job_상태도_롤백된다() {
        UUID batchId = createRunningBatch();
        UUID jobId = createJob(batchId);
        Instant jobStartedAt = startedAt.plusSeconds(5);
        assertTrue(jobService.tryStart(batchId, jobId, jobStartedAt));

        assertThrows(IllegalArgumentException.class,
                () -> batchService.cancel(batchId, startedAt.plusSeconds(1)));

        CollectionBatch batch = findBatch(batchId);
        CollectionJob job = findJob(jobId);
        assertAll(
                () -> assertEquals(CollectionExecutionStatus.RUNNING, batch.getStatus()),
                () -> assertNull(batch.getCompletedAt()),
                () -> assertEquals(CollectionExecutionStatus.RUNNING, job.getStatus()),
                () -> assertEquals(jobStartedAt, job.getStartedAt()),
                () -> assertNull(job.getCompletedAt())
        );
    }
}
