package com.todayfish.backend.collection.batch;

import com.todayfish.backend.collection.job.CollectionJob;
import com.todayfish.backend.collection.job.CollectionJobRepository;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.collection.model.CollectionSchedule;
import com.todayfish.backend.collection.model.ExecutionKeyGenerator;
import com.todayfish.backend.collection.model.ExecutionPurpose;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class CollectionBatchService {

    private final CollectionBatchRepository repository;
    private final CollectionJobRepository jobRepository;
    private final JsonMapper jsonMapper;

    public UUID getOrCreate(
            CollectionSchedule schedule,
            Instant scheduledAt,
            ExecutionPurpose purpose
    ) {
        String executionKey = ExecutionKeyGenerator.generateBatchKey(
                schedule,
                scheduledAt,
                purpose
        );

        UUID candidateId = UUID.randomUUID();

        int affectedRows = repository.insertIfAbsent(candidateId, executionKey, scheduledAt);

        if (affectedRows == 1) {
            return candidateId;
        }

        return repository.findByExecutionKey(executionKey)
                .map(CollectionBatch::getId)
                .orElseThrow(() -> new IllegalStateException(
                        "Existing batch not found: " + executionKey
                ));
    }

    public boolean tryStart(UUID batchId, Instant startedAt, List<String> targetInsightKeys) {
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(startedAt, "startedAt");

        List<String> snapshot = List.copyOf(targetInsightKeys);

        String targetInsightKeysJson = jsonMapper.writeValueAsString(snapshot);

        return repository.tryStart(batchId, startedAt, targetInsightKeysJson) == 1;
    }

    public void complete(UUID batchId, Instant completedAt, CollectionExecutionStatus result) {
        CollectionBatch batch = findForUpdates(batchId);

        boolean hasActiveJob = jobRepository
                .findAllByBatch_Id(batchId)
                .stream()
                .anyMatch(job -> !job.getStatus().isTerminal());

        if (hasActiveJob) {
            throw new IllegalStateException(
                    "Collection batch has unfinished jobs: " + batchId
            );
        }
        batch.complete(completedAt, result);
    }

    public void cancel(UUID batchId, Instant completeAt) {
        CollectionBatch batch = findForUpdates(batchId);
        batch.cancel(completeAt);
        List<CollectionJob> jobs = jobRepository.findAllByBatch_Id(batchId);

        for (CollectionJob job : jobs) {
            if (!job.getStatus().isTerminal()) {
                job.cancel(completeAt);
            }
        }
    }

    private CollectionBatch findForUpdates(UUID batchId) {
        Objects.requireNonNull(batchId, "batchId");

        return repository.findByIdForUpdate(batchId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Collection batch not found: " + batchId
                ));
    }
}
