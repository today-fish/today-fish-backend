package com.todayfish.backend.collection.request;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.batch.CollectionBatchRepository;
import com.todayfish.backend.collection.job.CollectionJob;
import com.todayfish.backend.collection.job.CollectionJobRepository;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class CollectionRequestService {

    private final CollectionBatchRepository batchRepository;
    private final CollectionJobRepository jobRepository;
    private final CollectionRequestRepository requestRepository;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public UUID getOrCreate(
            UUID batchId,
            UUID jobId,
            Map<String, Object> requestParams,
            String retryPolicyKey
    ) {
        validateRetryPolicyKey(retryPolicyKey);
        Map<String, Object> params = RequestParameters.immutableCopy(requestParams);
        String requestKey = RequestKeyGenerator.generateRequestKey(jobId, params);
        String requestParamsJson = jsonMapper.writeValueAsString(params);
        CollectionJob job = findJobInRunningBatch(batchId, jobId);

        if (job.getStatus() != CollectionExecutionStatus.PENDING
                && job.getStatus() != CollectionExecutionStatus.RUNNING) {
            throw new IllegalStateException("Cannot register request in job status: " + job.getStatus());
        }

        UUID candidateId = UUID.randomUUID();

        int affectedRows = requestRepository.insertIfAbsent(
                candidateId,
                jobId,
                requestKey,
                requestParamsJson,
                retryPolicyKey
        );

        if (affectedRows == 1) {
            return candidateId;
        }

        CollectionRequest existing = requestRepository.findByRequestKey(requestKey)
                .orElseThrow(() -> new IllegalStateException("Existing request not found: " + requestKey));

        if (!jobId.equals(existing.getJob().getId())
                || !params.equals(existing.getRequestParams())
                || !retryPolicyKey.equals(existing.getRetryPolicyKey())) {
            throw new IllegalStateException("Request key conflict: " + requestKey);
        }

        return existing.getId();
    }

    public Optional<RequestExecutionLease> tryStartExecution(
            UUID batchId,
            UUID jobId,
            UUID requestId,
            Duration leaseDuration
    ) {
        Objects.requireNonNull(requestId, "requestId");
        validatePositiveDuration(leaseDuration, "leaseDuration");

        CollectionJob job = findJobInRunningBatch(batchId, jobId);

        if (job.getStatus() != CollectionExecutionStatus.RUNNING) {
            return Optional.empty();
        }

        Optional<CollectionRequest> candidate = requestRepository.findByIdForUpdate(requestId, jobId);

        if (candidate.isEmpty()) {
            return Optional.empty();
        }

        CollectionRequest request = candidate.get();
        Instant now = clock.instant();

        if (!request.isReady(now)) {
            return Optional.empty();
        }

        UUID leaseToken = UUID.randomUUID();
        Instant leaseUntil = now.plus(leaseDuration);
        request.startExecution(leaseToken, now, leaseUntil);

        return Optional.of(new RequestExecutionLease(
                requestId,
                leaseToken,
                leaseUntil,
                request.getAttemptCount()
        ));
    }

    public void complete(
            UUID batchId,
            UUID jobId,
            UUID requestId,
            UUID leaseToken,
            RequestExecutionStatus result
    ) {
        CollectionRequest request = findRequestInRunningJob(batchId, jobId, requestId);
        request.complete(leaseToken, clock.instant(), result);
    }

    public void scheduleRetry(
            UUID batchId,
            UUID jobId,
            UUID requestId,
            UUID leaseToken,
            Duration retryDelay,
            String errorCode
    ) {
        validatePositiveDuration(retryDelay, "retryDelay");

        CollectionRequest request = findRequestInRunningJob(batchId, jobId, requestId);
        Instant now = clock.instant();

        Instant nextAttempt = now.plus(retryDelay);

        request.scheduleRetry(leaseToken, now, nextAttempt, errorCode);

    }

    public boolean tryRecoverExpiredExecution(
            UUID batchId,
            UUID jobId,
            UUID requestId,
            Duration retryDelay,
            String errorCode
    ) {
        validatePositiveDuration(retryDelay, "retryDelay");

        CollectionRequest request = findRequestInRunningJob(batchId, jobId, requestId);
        Instant now = clock.instant();

        return request.recoverExpiredExecution(now, now.plus(retryDelay), errorCode);
    }

    public void failPermanently(
            UUID batchId,
            UUID jobId,
            UUID requestId,
            UUID leaseToken,
            String errorCode
    ) {
        CollectionRequest request = findRequestInRunningJob(batchId, jobId, requestId);
        request.failPermanently(leaseToken, clock.instant(), errorCode);
    }

    public void excludeByPolicy(
            UUID batchId,
            UUID jobId,
            UUID requestId,
            String errorCode
    ) {
        CollectionRequest request = findRequestInRunningJob(batchId, jobId, requestId);
        request.excludeByPolicy(clock.instant(), errorCode);
    }

    private CollectionJob findJobInRunningBatch(UUID batchId, UUID jobId) {
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(jobId, "jobId");

        CollectionBatch batch = batchRepository.findByIdForUpdate(batchId)
                .orElseThrow(() -> new IllegalArgumentException("Collection batch not found: " + batchId));

        if (batch.getStatus() != CollectionExecutionStatus.RUNNING) {
            throw new IllegalStateException("Collection batch is not running: " + batchId);
        }

        return jobRepository.findByIdForUpdate(jobId, batchId)
                .orElseThrow(() -> new IllegalArgumentException("Collection job not found: " + jobId));
    }

    private CollectionRequest findRequestInRunningJob(UUID batchId, UUID jobId, UUID requestId) {
        Objects.requireNonNull(requestId, "requestId");

        CollectionJob job = findJobInRunningBatch(batchId, jobId);

        if (job.getStatus() != CollectionExecutionStatus.RUNNING) {
            throw new IllegalStateException("Collection job is not running: " + jobId);
        }

        return requestRepository.findByIdForUpdate(requestId, jobId)
                .orElseThrow(() -> new IllegalArgumentException("Collection request not found: " + requestId));
    }

    private void validatePositiveDuration(Duration duration, String fieldName) {
        Objects.requireNonNull(duration, fieldName);
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(fieldName + " must be positive");
        }
    }

    private void validateRetryPolicyKey(String retryPolicyKey) {
        if (retryPolicyKey == null || retryPolicyKey.isBlank() || retryPolicyKey.length() > 255) {
            throw new IllegalArgumentException("Invalid retryPolicyKey");
        }
    }
}

