package com.todayfish.backend.collection.batch;

import jakarta.persistence.LockModeType;
import org.springframework.context.annotation.Description;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface CollectionBatchRepository extends JpaRepository<CollectionBatch, UUID> {
    Optional<CollectionBatch> findByExecutionKey(String executionKey);


    @Modifying
    @Query(value = """
            INSERT INTO collection_batch (
                id,
                execution_key,
                scheduled_at,
                status,
                publication_status
            )
            VALUES (
                :id,
                :executionKey,
                :scheduledAt,
                'PENDING',
                'NOT_PUBLISHED'
            )
            ON CONFLICT (execution_key) DO NOTHING
            """, nativeQuery = true)
    @Description("존재하지 않을 경우 생성한다. 1: 신규생성, 0: 기존 데이터 존재")
    int insertIfAbsent(
            @Param("id") UUID id,
            @Param("executionKey") String executionKey,
            @Param("scheduledAt") Instant scheduledAt
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query(value = """
            UPDATE collection_batch
            SET status = 'RUNNING',
                started_at = :startedAt,
                target_insight_keys = CAST(:targetInsightKeys AS jsonb)
            WHERE id = :id
                AND status = 'PENDING'
            """, nativeQuery = true
    )
    @Description("실행권 획득을 시도한다. 1: 실행권 획득, 0: 실행권 미획득")
    int tryStart(
            @Param("id") UUID id,
            @Param("startedAt") Instant startedAt,
            @Param("targetInsightKeys") String targetInsightKeys
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT b
            FROM CollectionBatch b
            WHERE b.id = :id
            """)
    Optional<CollectionBatch> findByIdForUpdate(@Param("id") UUID id);
}
