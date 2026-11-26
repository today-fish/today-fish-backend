package com.todayfish.backend.collection.job;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.collection.model.CollectionType;
import com.todayfish.backend.collection.publicapi.model.Dataset;
import com.todayfish.backend.collection.publicapi.model.Provider;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "collection_job")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CollectionJob {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "batch_id", nullable = false, updatable = false)
    private CollectionBatch batch;

    @Column(nullable = false, unique = true, updatable = false)
    private String executionKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private CollectionType collectionType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Provider provider;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Dataset dataset;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private CollectionExecutionStatus status;

    @Column(nullable = false, updatable = false)
    private Instant scheduledAt;

    private Instant startedAt;

    private Instant completedAt;

    private String errorCode;

    private CollectionJob(CollectionBatch batch,
                          String executionKey,
                          CollectionType collectionType,
                          Provider provider,
                          Dataset dataset,
                          Instant scheduledAt) {

        if (executionKey == null || executionKey.isBlank()) {
            throw new IllegalArgumentException("Execution key must not be blank");
        }

        this.batch = Objects.requireNonNull(batch);
        this.executionKey = executionKey;
        this.collectionType = Objects.requireNonNull(collectionType);
        this.provider = Objects.requireNonNull(provider);
        this.dataset = Objects.requireNonNull(dataset);
        this.scheduledAt = Objects.requireNonNull(scheduledAt);
        this.status = CollectionExecutionStatus.PENDING;
    }

    public static CollectionJob create(
            CollectionBatch batch,
            String executionKey,
            CollectionType collectionType,
            Provider provider,
            Dataset dataset,
            Instant scheduledAt
    ) {
        return new CollectionJob(batch, executionKey, collectionType, provider, dataset, scheduledAt);
    }

    public void start(Instant startedAt) {
        validateStatus(CollectionExecutionStatus.PENDING);

        Objects.requireNonNull(startedAt);
        this.startedAt = startedAt;
        this.status = CollectionExecutionStatus.RUNNING;
    }

    public void complete(
            Instant completedAt,
            CollectionExecutionStatus result,
            String errorCode
    ) {
        validateStatus(CollectionExecutionStatus.RUNNING);

        if (result != CollectionExecutionStatus.SUCCEEDED
                && result != CollectionExecutionStatus.PARTIAL_SUCCESS
                && result != CollectionExecutionStatus.FAILED) {
            throw new IllegalArgumentException("Invalid completion status: " + result);
        }

        validateCompletedAt(completedAt);
        this.completedAt = completedAt;
        this.status = result;
        this.errorCode = errorCode;
    }

    public void cancel(Instant completedAt) {
        if (this.status != CollectionExecutionStatus.PENDING
                && this.status != CollectionExecutionStatus.RUNNING) {
            throw new IllegalStateException("Cannot cancel job in status: " + this.status);
        }

        validateCompletedAt(completedAt);

        this.completedAt = completedAt;
        this.status = CollectionExecutionStatus.CANCELED;
    }

    private void validateStatus(CollectionExecutionStatus expected) {
        if (this.status != expected) {
            throw new IllegalStateException("Expected status: " + expected
                    + ", but actual status: " + this.status);
        }
    }

    private void validateCompletedAt(Instant completedAt) {
        Objects.requireNonNull(completedAt);

        if (this.startedAt != null && completedAt.isBefore(this.startedAt)) {
            throw new IllegalArgumentException("Completion time must not precede start time");
        }
    }
}
