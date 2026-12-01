package com.todayfish.backend.collection.job;

import jakarta.persistence.LockModeType;
import org.springframework.context.annotation.Description;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CollectionJobRepository
        extends JpaRepository<CollectionJob, UUID> {

    Optional<CollectionJob> findByExecutionKey(
            String executionKey
    );

    List<CollectionJob> findAllByBatch_Id(
            UUID batchId
    );

    @Modifying
    @Query(value = """
            INSERT INTO collection_job (
                id,
                batch_id,
                execution_key,
                collection_type,
                provider,
                dataset,
                status,
                scheduled_at
            )
            VALUES (
                :id,
                :batchId,
                :executionKey,
                :collectionType,
                :provider,
                :dataset,
                'PENDING',
                :scheduledAt
            )
            ON CONFLICT (execution_key) DO NOTHING
            """, nativeQuery = true)
    @Description("존재하지 않을 경우 생성한다. 1: 신규생성, 0: 기존 데이터 존재")
    int insertIfAbsent(
            @Param("id") UUID id,
            @Param("batchId") UUID batchId,
            @Param("executionKey") String executionKey,
            @Param("collectionType") String collectionType,
            @Param("provider") String provider,
            @Param("dataset") String dataset,
            @Param("scheduledAt") Instant scheduledAt
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query(value = """
            UPDATE collection_job
            SET status = 'RUNNING',
                started_at = :startedAt
            WHERE id = :id
              AND status = 'PENDING'
            """, nativeQuery = true)
    @Description("실행권 획득을 시도한다. 1: 실행권 획득, 0: 실행권 미획득")
    int tryStart(
            @Param("id") UUID id,
            @Param("startedAt") Instant startedAt
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT j
            FROM CollectionJob j
            WHERE j.id = :id
                AND j.batch.id = :batchId
            """)
    Optional<CollectionJob> findByIdForUpdate(
            @Param("id") UUID id,
            @Param("batchId") UUID batchId
    );
}