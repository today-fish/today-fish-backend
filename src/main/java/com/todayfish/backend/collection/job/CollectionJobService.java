package com.todayfish.backend.collection.job;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.batch.CollectionBatchRepository;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.collection.model.ExecutionKeyGenerator;
import com.todayfish.backend.collection.model.JobDefinition;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class CollectionJobService {

    private final CollectionBatchRepository batchRepository;
    private final CollectionJobRepository jobRepository;

    public UUID getOrCreate(
            UUID batchId,
            JobDefinition definition
    ) {
        Objects.requireNonNull(definition, "definition");

        CollectionBatch batch = findBatchForUpdate(batchId);
        validateRunningBatch(batch);

        String executionKey = ExecutionKeyGenerator.generateJobKey(batchId, definition);

        UUID candidateId = UUID.randomUUID();

        int affectedRows = jobRepository.insertIfAbsent(
                candidateId,
                batchId,
                executionKey,
                definition.getCollectionType().name(),
                definition.getProvider().name(),
                definition.getDataset().name(),
                batch.getScheduledAt()
        );

        if (affectedRows == 1) {
            return candidateId;
        }

        return jobRepository.findByExecutionKey(executionKey)
                .map(CollectionJob::getId)
                .orElseThrow(() -> new IllegalStateException(
                        "Existing job not found: " + executionKey
                ));
    }

    public boolean tryStart(UUID batchId, UUID jobId, Instant startedAt) {
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(startedAt, "startedAt");

        CollectionBatch batch = findBatchForUpdate(batchId);

        if (batch.getStatus() != CollectionExecutionStatus.RUNNING) {
            return false;
        }

        if (jobRepository.findByIdForUpdate(jobId, batchId).isEmpty()) {
            return false;
        }

        return jobRepository.tryStart(jobId, startedAt) == 1;
    }

    public void complete(
            UUID batchId,
            UUID jobId,
            Instant completedAt,
            CollectionExecutionStatus result,
            String errorCode
    ) {
        CollectionBatch batch = findBatchForUpdate(batchId);
        validateRunningBatch(batch);

        CollectionJob job = findJobForUpdate(batchId, jobId);

        job.complete(completedAt, result, errorCode);
    }

    public void cancel(UUID batchId, UUID jobId, Instant completedAt) {
        CollectionBatch batch = findBatchForUpdate(batchId);
        validateRunningBatch(batch);

        CollectionJob job = findJobForUpdate(batchId, jobId);

        job.cancel(completedAt);
    }

    private CollectionBatch findBatchForUpdate(UUID batchId) {
        Objects.requireNonNull(batchId, "batchId");
        return batchRepository.findByIdForUpdate(batchId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Collection batch not found: " + batchId
                ));
    }

    private CollectionJob findJobForUpdate(UUID batchId, UUID jobId) {
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(jobId, "jobId");

        return jobRepository.findByIdForUpdate(jobId, batchId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Collection job not found: " + jobId
                ));
    }

    private void validateRunningBatch(CollectionBatch batch) {
        if (batch.getStatus() != CollectionExecutionStatus.RUNNING) {
            throw new IllegalStateException(
                    "Collection batch is not running: " + batch.getId()
            );
        }
    }
}
