package com.todayfish.backend.collection.request;

import jakarta.persistence.LockModeType;
import org.springframework.context.annotation.Description;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CollectionRequestRepository
        extends JpaRepository<CollectionRequest, UUID> {

    Optional<CollectionRequest> findByRequestKey(String requestKey);

    List<CollectionRequest> findAllByJobId(UUID jobId);

    @Modifying
    @Query(value = """
            INSERT INTO collection_request (
                id,
                job_id,
                request_key,
                request_params,
                retry_policy_key,
                status,
                attempt_count
            )
            VALUES (
                :id,
                :jobId,
                :requestKey,
                CAST(:requestParams AS jsonb),
                :retryPolicyKey,
                'PENDING',
                0
            )
            ON CONFLICT (request_key) DO NOTHING
            """, nativeQuery = true)
    @Description("존재하지 않을 경우 생성한다. 1: 신규생성, 0: 기존 데이터 존재")
    int insertIfAbsent(
            @Param("id") UUID id,
            @Param("jobId") UUID jobId,
            @Param("requestKey") String requestKey,
            @Param("requestParams") String requestParams,
            @Param("retryPolicyKey") String retryPolicyKey
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT r
            FROM CollectionRequest r
            WHERE r.id = :id
              AND r.job.id = :jobId
            """)
    Optional<CollectionRequest> findByIdForUpdate(
            @Param("id") UUID id,
            @Param("jobId") UUID jobId
    );

    @Query("""
            SELECT r.id
            FROM CollectionRequest r
            WHERE r.job.id = :jobId
              AND (
                  r.status =
                      com.todayfish.backend.collection.request.RequestExecutionStatus.PENDING
                  OR (
                      r.status =
                          com.todayfish.backend.collection.request.RequestExecutionStatus.RETRY_PENDING
                      AND r.nextAttemptAt <= :now
                  )
              )
            ORDER BY r.id
            """)
    List<UUID> findReadyRequestIds(
            @Param("jobId") UUID jobId,
            @Param("now") Instant now,
            Pageable pageable
    );

    @Query("""
            SELECT r.id
            FROM CollectionRequest r
            WHERE r.job.id = :jobId
              AND r.status =
                  com.todayfish.backend.collection.request.RequestExecutionStatus.RUNNING
              AND r.leaseUntil <= :now
            ORDER BY r.id
            """)
    List<UUID> findExpiredRequestIds(
            @Param("jobId") UUID jobId,
            @Param("now") Instant now,
            Pageable pageable
    );
}
