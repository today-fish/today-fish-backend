package com.todayfish.backend.collection.request;

import com.todayfish.backend.collection.job.CollectionJob;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "collection_request")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CollectionRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "job_id",
            nullable = false,
            updatable = false
    )
    private CollectionJob job;

    @Column(nullable = false, unique = true, updatable = false)
    private String requestKey;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(
            nullable = false,
            updatable = false,
            columnDefinition = "jsonb"
    )
    private Map<String, Object> requestParams;

    @Column(nullable = false, updatable = false)
    private String retryPolicyKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private RequestExecutionStatus status;

    @Column(nullable = false)
    private int attemptCount;

    private Instant nextAttemptAt;

    private UUID leaseToken;

    private Instant leaseUntil;

    private Instant completedAt;

    private String errorCode;

    private CollectionRequest(
            CollectionJob job,
            String requestKey,
            Map<String, Object> requestParams,
            String retryPolicyKey
    ) {
        this.job = Objects.requireNonNull(job, "job");
        this.requestKey = requireNonBlank(
                requestKey, "requestKey"
        );
        this.requestParams = RequestParameters.immutableCopy(requestParams);
        this.retryPolicyKey = requireNonBlank(
                retryPolicyKey, "retryPolicyKey"
        );

        this.status = RequestExecutionStatus.PENDING;
        this.attemptCount = 0;
    }

    public static CollectionRequest create(
            CollectionJob job,
            String requestKey,
            Map<String, Object> requestParams,
            String retryPolicyKey
    ) {
        return new CollectionRequest(
                job,
                requestKey,
                requestParams,
                retryPolicyKey
        );
    }

    public void startExecution(
            UUID leaseToken,
            Instant now,
            Instant leaseUntil
    ) {
        Objects.requireNonNull(leaseToken, "leaseToken");
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(leaseUntil, "leaseUntil");

        if (status != RequestExecutionStatus.PENDING && status != RequestExecutionStatus.RETRY_PENDING) {
            throw new IllegalStateException("Cannot start request in status: " + status);
        }

        if (status == RequestExecutionStatus.RETRY_PENDING && now.isBefore(nextAttemptAt)) {
            throw new IllegalStateException("Retry time has not arrived");
        }

        if (!leaseUntil.isAfter(now)) {
            throw new IllegalArgumentException("Lease expiration must be after start time");
        }

        this.attemptCount = Math.incrementExact(attemptCount);
        this.leaseToken = leaseToken;
        this.leaseUntil = leaseUntil;
        this.nextAttemptAt = null;
        this.status = RequestExecutionStatus.RUNNING;
    }

    public void complete(
            UUID leaseToken,
            Instant now,
            RequestExecutionStatus result
    ) {
        validateLease(leaseToken, now);

        if (result != RequestExecutionStatus.SUCCEEDED && result != RequestExecutionStatus.NO_DATA) {
            throw new IllegalArgumentException("Invalid completion status: " + result);
        }

        finish(result, now, null);
    }

    public void scheduleRetry(
            UUID leaseToken,
            Instant now,
            Instant nextAttemptAt,
            String errorCode
    ) {
        validateLease(leaseToken, now);

        Objects.requireNonNull(nextAttemptAt, "nextAttemptAt");

        if (!nextAttemptAt.isAfter(now)) {
            throw new IllegalArgumentException(
                    "Next attempt time must be after current time"
            );
        }

        String validatedErrorCode = requireNonBlank(
                errorCode, "errorCode"
        );

        setRetryPending(nextAttemptAt, validatedErrorCode);
    }

    public boolean recoverExpiredExecution(
            Instant now,
            Instant nextAttemptAt,
            String errorCode
    ) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(nextAttemptAt, "nextAttemptAt");

        if (status != RequestExecutionStatus.RUNNING || now.isBefore(leaseUntil)) {
            return false;
        }

        if (!nextAttemptAt.isAfter(now)) {
            throw new IllegalArgumentException("Next attempt time must be after current time");
        }

        setRetryPending(nextAttemptAt, requireNonBlank(errorCode, "errorCode"));
        return true;
    }

    public void failPermanently(
            UUID leaseToken,
            Instant now,
            String errorCode
    ) {
        validateLease(leaseToken, now);

        finish(
                RequestExecutionStatus.FAILED_PERMANENT,
                now,
                requireNonBlank(errorCode, "errorCode")
        );
    }

    public void excludeByPolicy(
            Instant now,
            String errorCode
    ) {
        Objects.requireNonNull(now, "now");

        if (status != RequestExecutionStatus.PENDING) {
            throw new IllegalStateException("Cannot exclude request in status: " + status);
        }

        finish(
                RequestExecutionStatus.EXCLUDED_BY_POLICY,
                now,
                requireNonBlank(errorCode, "errorCode")
        );
    }

    public Map<String, Object> getRequestParams() {
        return RequestParameters.immutableCopy(requestParams);
    }

    private void validateLease(UUID leaseToken, Instant now) {
        Objects.requireNonNull(leaseToken, "leaseToken");
        Objects.requireNonNull(now, "now");

        if (status != RequestExecutionStatus.RUNNING) {
            throw new IllegalStateException("Request is not running: " + status);
        }

        if (!leaseToken.equals(this.leaseToken)) {
            throw new IllegalStateException("Lease token does not match");
        }

        if (!now.isBefore(this.leaseUntil)) {
            throw new IllegalStateException("Lease has expired");
        }
    }

    private void finish(
            RequestExecutionStatus result,
            Instant completedAt,
            String errorCode
    ) {
        this.status = result;
        this.completedAt = completedAt;
        this.errorCode = errorCode;
        this.nextAttemptAt = null;

        clearLease();
    }

    private void clearLease() {
        this.leaseToken = null;
        this.leaseUntil = null;
    }

    private void setRetryPending(Instant nextAttemptAt, String errorCode) {
        this.status = RequestExecutionStatus.RETRY_PENDING;
        this.nextAttemptAt = nextAttemptAt;
        this.errorCode = errorCode;
        clearLease();
    }

    private static String requireNonBlank(
            String value,
            String fieldName
    ) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    fieldName + " must not be blank"
            );
        }

        return value;
    }

    public boolean isReady(Instant now) {
        Objects.requireNonNull(now, "now");

        return switch (status) {
            case PENDING -> true;
            case RETRY_PENDING -> !now.isBefore(nextAttemptAt);
            case RUNNING, SUCCEEDED, NO_DATA,
                 EXCLUDED_BY_POLICY, FAILED_PERMANENT -> false;
        };
    }
}
