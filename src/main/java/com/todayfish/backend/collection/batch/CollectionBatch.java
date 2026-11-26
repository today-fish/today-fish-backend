package com.todayfish.backend.collection.batch;

import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "collection_batch")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CollectionBatch {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true, updatable = false)
    private String executionKey;

    @Column(nullable = false, updatable = false)
    private Instant scheduledAt;

    private Instant startedAt;

    private Instant completedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private CollectionExecutionStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private List<String> targetInsightKeys;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PublicationStatus publicationStatus;

    private Instant publishedAt;

    private CollectionBatch(String executionKey, Instant scheduledAt) {
        if (executionKey == null || executionKey.isBlank()) {
            throw new IllegalArgumentException("Execution key must not be blank");
        }
        this.executionKey = executionKey;
        this.scheduledAt = Objects.requireNonNull(scheduledAt);
        this.status = CollectionExecutionStatus.PENDING;
        this.publicationStatus = PublicationStatus.NOT_PUBLISHED;
    }

    public static CollectionBatch create(String executionKey, Instant scheduledAt) {
        return new CollectionBatch(executionKey, scheduledAt);
    }

    public void start(Instant startedAt, List<String> targetInsightKeys) {
        validateStatus(CollectionExecutionStatus.PENDING);

        Objects.requireNonNull(startedAt);
        List<String> keys = List.copyOf(targetInsightKeys);

        this.startedAt = startedAt;
        this.targetInsightKeys = keys;
        this.status = CollectionExecutionStatus.RUNNING;
    }

    public void complete(Instant completedAt, CollectionExecutionStatus result) {
        validateStatus(CollectionExecutionStatus.RUNNING);

        if (result != CollectionExecutionStatus.SUCCEEDED
                && result != CollectionExecutionStatus.PARTIAL_SUCCESS
                && result != CollectionExecutionStatus.FAILED) {
            throw new IllegalArgumentException("Invalid completion status: " + result);
        }

        validateCompletedAt(completedAt);

        this.completedAt = completedAt;
        this.status = result;
    }

    public void cancel(Instant completedAt) {
        if (this.status != CollectionExecutionStatus.PENDING
                && this.status != CollectionExecutionStatus.RUNNING) {
            throw new IllegalStateException("Cannot cancel batch in status: " + this.status);
        }

        validateCompletedAt(completedAt);
        this.completedAt = completedAt;
        this.status = CollectionExecutionStatus.CANCELED;
    }

    public List<String> getTargetInsightKeys() {
        return this.targetInsightKeys == null ? null : List.copyOf(this.targetInsightKeys);
    }

    private void validateCompletedAt(Instant completedAt) {
        Objects.requireNonNull(completedAt);
        if (this.startedAt != null && completedAt.isBefore(this.startedAt)) {
            throw new IllegalArgumentException("Completion time must not precede start time");
        }
    }

    private void validateStatus(CollectionExecutionStatus expected) {
        if (this.status != expected) {
            throw new IllegalArgumentException("Expected status: " + expected + ", but actual status: " + this.status);
        }
    }
}
