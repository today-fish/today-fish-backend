package com.todayfish.backend.collection.orchestration;

import com.todayfish.backend.collection.batch.CollectionBatchService;
import com.todayfish.backend.collection.job.CollectionJobService;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.collection.model.CollectionSchedule;
import com.todayfish.backend.collection.model.ExecutionPurpose;
import com.todayfish.backend.collection.model.JobDefinition;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Slf4j
@Service
public class CollectionOrchestrator {
    private static final int MAX_CONCURRENT_JOBS = 3;
    private static final String JOB_EXECUTION_ERROR = "JOB_EXECUTION_ERROR";
    private static final String JOB_RESULT_NULL = "JOB_RESULT_NULL";
    private final CollectionBatchService batchService;
    private final CollectionJobService jobService;
    private final TransactionTemplate transactionTemplate;

    public CollectionOrchestrator(
            CollectionBatchService batchService,
            CollectionJobService jobService,
            PlatformTransactionManager transactionManager
    ) {
        this.batchService = batchService;
        this.jobService = jobService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(propagation = Propagation.NEVER)
    public Optional<CollectionExecutionStatus> execute(
            Instant scheduledAt,
            List<String> targetInsightKeys,
            List<JobDefinition> definitions,
            CollectionJobExecutor jobExecutor
    ) {
        Objects.requireNonNull(scheduledAt, "scheduledAt");
        Objects.requireNonNull(jobExecutor, "jobExecutor");

        List<String> targetKeys = List.copyOf(targetInsightKeys);
        List<JobDefinition> jobs = List.copyOf(definitions);

        if (jobs.isEmpty()) {
            throw new IllegalArgumentException("Job definition must not be empty");
        }

        if (new HashSet<>(jobs).size() != jobs.size()) {
            throw new IllegalArgumentException("Duplicate job definition");
        }

        Optional<PreparedBatch> prepared = prepare(scheduledAt, targetKeys, jobs);

        if (prepared.isEmpty()) {
            log.info("Collection batch skipped. scheduledAt={}", scheduledAt);
            return Optional.empty();
        }

        PreparedBatch batch = prepared.orElseThrow();

        List<CollectionExecutionStatus> results = executeJobs(
                batch,
                scheduledAt,
                jobExecutor
        );

        CollectionExecutionStatus result = summarize(results);

        batchService.complete(
                batch.batchId(),
                Instant.now(),
                result
        );

        log.info("Collection batch completed. batchId={}, status={}", batch.batchId(), result);

        return Optional.of(result);
    }

    private Optional<PreparedBatch> prepare(
            Instant scheduledAt,
            List<String> targetInsightKeys,
            List<JobDefinition> definitions
    ) {
        return Objects.requireNonNull(
                transactionTemplate.execute(status -> {
                    UUID batchId = batchService.getOrCreate(
                            CollectionSchedule.DAILY_COLLECTION,
                            scheduledAt,
                            ExecutionPurpose.REGULAR
                    );

                    boolean acquired = batchService.tryStart(
                            batchId,
                            Instant.now(),
                            targetInsightKeys
                    );

                    if (!acquired) {
                        return Optional.empty();
                    }

                    List<PreparedJob> jobs = definitions.stream()
                            .map(definition -> new PreparedJob(
                                    jobService.getOrCreate(batchId, definition), definition))
                            .toList();
                    return Optional.of(new PreparedBatch(batchId, jobs));
                })
        );
    }

    private CollectionExecutionStatus executeJob(
            UUID batchId,
            PreparedJob job,
            Instant scheduledAt,
            CollectionJobExecutor jobExecutor
    ) {
        boolean acquired = jobService.tryStart(batchId, job.jobId(), Instant.now());

        if (!acquired) {
            log.warn(
                    "Job execution rejected. batchId={}, jobId={}, definition={}",
                    batchId,
                    job.jobId(),
                    job.definition()
            );
            throw new IllegalStateException(
                    "Job execution could not be acquired: " + job.jobId()
            );
        }

        JobExecutionOutcome outcome = executeSafely(
                batchId,
                job,
                scheduledAt,
                jobExecutor
        );

        jobService.complete(
                batchId,
                job.jobId(),
                Instant.now(),
                outcome.status(),
                outcome.errorCode()
        );

        log.info("Collection job completed. batchId={}, jobId={}, status={}",
                batchId,
                job.jobId(),
                outcome.status()
        );

        return outcome.status();
    }

    private JobExecutionOutcome executeSafely(
            UUID batchId,
            PreparedJob job,
            Instant scheduledAt,
            CollectionJobExecutor jobExecutor
    ) {
        JobExecutionOutcome outcome;

        try {
            outcome = jobExecutor.execute(
                    job.jobId(),
                    job.definition(),
                    scheduledAt
            );
        } catch (RuntimeException e) {
            log.error(
                    "Job execution failed. batchId={}, jobId={}, definition={}",
                    batchId,
                    job.jobId(),
                    job.definition(),
                    e
            );

            return JobExecutionOutcome.failed(JOB_EXECUTION_ERROR);
        }

        if (outcome == null) {
            log.error(
                    "Job execution returned null. batchId={}, jobId={}, definition={}",
                    batchId,
                    job.jobId(),
                    job.definition()
            );

            return JobExecutionOutcome.failed(JOB_RESULT_NULL);
        }

        return outcome;
    }

    private List<CollectionExecutionStatus> executeJobs(
            PreparedBatch batch,
            Instant scheduledAt,
            CollectionJobExecutor jobExecutor
    ) {
        int threadCount = Math.min(MAX_CONCURRENT_JOBS, batch.jobs().size());

        try (ExecutorService executor = Executors.newFixedThreadPool(threadCount)) {
            List<CompletableFuture<CollectionExecutionStatus>> futures = batch.jobs().stream()
                    .map(job -> CompletableFuture.supplyAsync(
                            () -> executeJob(
                                    batch.batchId(),
                                    job,
                                    scheduledAt,
                                    jobExecutor
                            ),
                            executor
                    ))
                    .toList();

            CompletableFuture.allOf(
                    futures.toArray(CompletableFuture<?>[]::new)
            ).join();

            return futures.stream()
                    .map(CompletableFuture::join)
                    .toList();
        }
    }

    static CollectionExecutionStatus summarize(
            List<CollectionExecutionStatus> results
    ) {
        if (results.isEmpty()) {
            throw new IllegalArgumentException(
                    "Job results must not be empty"
            );
        }

        for (CollectionExecutionStatus result : results) {
            switch (result) {
                case SUCCEEDED, PARTIAL_SUCCESS, FAILED -> {
                }
                default -> throw new IllegalArgumentException(
                        "Invalid job result:" + result
                );
            }
        }

        boolean allSucceeded = results.stream()
                .allMatch(status -> status == CollectionExecutionStatus.SUCCEEDED);

        if (allSucceeded) {
            return CollectionExecutionStatus.SUCCEEDED;
        }

        boolean hasSuccess = results.stream()
                .anyMatch(status -> status == CollectionExecutionStatus.SUCCEEDED
                        || status == CollectionExecutionStatus.PARTIAL_SUCCESS);

        return hasSuccess ? CollectionExecutionStatus.PARTIAL_SUCCESS : CollectionExecutionStatus.FAILED;
    }

    private record PreparedJob(UUID jobId, JobDefinition definition) {
    }

    private record PreparedBatch(UUID batchId, List<PreparedJob> jobs) {
    }
}
