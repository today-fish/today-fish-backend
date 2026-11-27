package com.todayfish.backend.collection.batch;

import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.config.TestcontainersConfig;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
public class CollectionBatchRepositoryTest {

    @Autowired
    private CollectionBatchRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    private static final Instant SCHEDULED_AT =
            Instant.parse("2026-11-28T00:00:00Z");

    private static final Instant STARTED_AT =
            SCHEDULED_AT.plusSeconds(1);

    private static final Instant COMPLETED_AT =
            STARTED_AT.plusSeconds(10);

    private static final List<String> TARGET_KEYS =
            List.of("key-1", "key-2");

    private static final String TARGET_KEYS_JSON =
            """
                    ["key-1", "key-2"]
                    """;

    @Test
    void Repository_빈이_정상적으로_등록된다() {
        assertNotNull(repository);
    }

    @Test
    void 테스트용_PostgreSQL에_연결한다() {
        String database = jdbcTemplate.queryForObject(
                "SELECT current_database()",
                String.class
        );

        assertEquals("todayfish_test", database);
    }

    @Test
    void Flyway_마이그레이션이_정상적으로_작동한다() {
        Boolean success = jdbcTemplate.queryForObject("""
                SELECT success
                FROM flyway_schema_history
                WHERE version = '1'
                """, Boolean.class);

        assertEquals(Boolean.TRUE, success);
    }

    @Test
    void Batch를_저장하고_실행_키로_조회한다() {
        // given
        String executionKey = "batch-test-001";

        CollectionBatch batch = CollectionBatch.create(executionKey, SCHEDULED_AT);

        // when
        repository.saveAndFlush(batch);
        entityManager.clear();

        CollectionBatch actual = repository.findByExecutionKey(executionKey)
                .orElseThrow();

        // then
        assertNotNull(batch.getId());
        assertNotSame(batch, actual);

        assertEquals(batch.getId(), actual.getId());
        assertEquals(executionKey, actual.getExecutionKey());
        assertEquals(SCHEDULED_AT, actual.getScheduledAt());

        assertEquals(
                CollectionExecutionStatus.PENDING,
                actual.getStatus()
        );

        assertEquals(
                PublicationStatus.NOT_PUBLISHED,
                actual.getPublicationStatus()
        );

        assertNull(actual.getStartedAt());
        assertNull(actual.getCompletedAt());
        assertNull(actual.getPublishedAt());
        assertNull(actual.getTargetInsightKeys());
    }

    @Test
    void 존재하지_않는_실행_키를_조회하면_빈_Optional을_반환한다() {
        assertTrue(
                repository.findByExecutionKey("non-existent-key")
                        .isEmpty()
        );
    }

    @Test
    void 실행_키가_존재하지_않으면_Batch를_생성한다() {
        // given
        UUID id = UUID.randomUUID();
        String executionKey = "batch-test-002";

        // when
        int affectedRows = repository.insertIfAbsent(
                id,
                executionKey,
                SCHEDULED_AT
        );

        entityManager.clear();

        // then
        assertEquals(1, affectedRows);

        CollectionBatch actual = repository.findByExecutionKey(executionKey)
                .orElseThrow();

        assertEquals(id, actual.getId());
        assertEquals(SCHEDULED_AT, actual.getScheduledAt());

        assertEquals(
                CollectionExecutionStatus.PENDING,
                actual.getStatus()
        );

        assertEquals(
                PublicationStatus.NOT_PUBLISHED,
                actual.getPublicationStatus()
        );
    }

    @Test
    void 동일한_실행_키로_생성하면_기존_Batch를_유지한다() {
        // given
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();

        String executionKey = "batch-test-003";

        int firstResult = repository.insertIfAbsent(
                firstId,
                executionKey,
                SCHEDULED_AT
        );

        // when
        int secondResult = repository.insertIfAbsent(
                secondId,
                executionKey,
                SCHEDULED_AT.plusSeconds(60)
        );

        entityManager.clear();

        // then
        assertEquals(1, firstResult);
        assertEquals(0, secondResult);

        CollectionBatch actual =
                repository.findByExecutionKey(executionKey)
                        .orElseThrow();

        assertEquals(firstId, actual.getId());
        assertEquals(SCHEDULED_AT, actual.getScheduledAt());
        assertFalse(repository.existsById(secondId));
    }

    @Test
    void JPA로_저장한_Batch와_같은_실행_키는_다시_생성하지_않는다() {
        String executionKey = "batch-jpa-duplicate";
        CollectionBatch saved = repository.saveAndFlush(CollectionBatch.create(executionKey, SCHEDULED_AT));
        UUID duplicateId = UUID.randomUUID();

        int affectedRows = repository.insertIfAbsent(
                duplicateId, executionKey, SCHEDULED_AT.plusSeconds(60));
        entityManager.clear();

        CollectionBatch actual = repository.findByExecutionKey(executionKey).orElseThrow();
        assertAll(
                () -> assertEquals(0, affectedRows),
                () -> assertEquals(saved.getId(), actual.getId()),
                () -> assertEquals(SCHEDULED_AT, actual.getScheduledAt()),
                () -> assertFalse(repository.existsById(duplicateId))
        );
    }

    @Test
    void 종료된_Batch와_같은_실행_키로_등록해도_결과를_유지한다() {
        String executionKey = "batch-completed-duplicate";
        UUID originalId = UUID.randomUUID();
        assertEquals(1, repository.insertIfAbsent(originalId, executionKey, SCHEDULED_AT));
        assertEquals(1, repository.tryStart(originalId, STARTED_AT, TARGET_KEYS_JSON));
        CollectionBatch completed = repository.findById(originalId).orElseThrow();
        completed.complete(COMPLETED_AT, CollectionExecutionStatus.SUCCEEDED);
        entityManager.flush();
        entityManager.clear();

        UUID duplicateId = UUID.randomUUID();
        int affectedRows = repository.insertIfAbsent(
                duplicateId, executionKey, SCHEDULED_AT.plusSeconds(60));
        entityManager.clear();

        CollectionBatch actual = repository.findByExecutionKey(executionKey).orElseThrow();
        assertAll(
                () -> assertEquals(0, affectedRows),
                () -> assertEquals(originalId, actual.getId()),
                () -> assertEquals(CollectionExecutionStatus.SUCCEEDED, actual.getStatus()),
                () -> assertEquals(STARTED_AT, actual.getStartedAt()),
                () -> assertEquals(COMPLETED_AT, actual.getCompletedAt()),
                () -> assertEquals(TARGET_KEYS, actual.getTargetInsightKeys()),
                () -> assertFalse(repository.existsById(duplicateId))
        );
    }

    @Test
    void PENDING_Batch의_실행권을_획득한다() {
        // given
        UUID id = createPendingBatch();

        CollectionBatch before =
                repository.findById(id).orElseThrow();

        assertTrue(entityManager.contains(before));

        // when
        int affectedRows = repository.tryStart(
                id,
                STARTED_AT,
                TARGET_KEYS_JSON
        );

        // then
        assertEquals(1, affectedRows);

        assertFalse(entityManager.contains(before));

        assertEquals(
                CollectionExecutionStatus.PENDING,
                before.getStatus()
        );

        CollectionBatch actual =
                repository.findById(id).orElseThrow();

        assertNotSame(before, actual);

        assertEquals(
                CollectionExecutionStatus.RUNNING,
                actual.getStatus()
        );

        assertEquals(STARTED_AT, actual.getStartedAt());
        assertEquals(TARGET_KEYS, actual.getTargetInsightKeys());
        assertNull(actual.getCompletedAt());

        assertEquals(
                PublicationStatus.NOT_PUBLISHED,
                actual.getPublicationStatus()
        );
    }

    @Test
    void RUNNING_Batch의_실행권을_다시_획득할_수_없다() {
        // given
        UUID id = createPendingBatch();

        int firstResult = repository.tryStart(
                id,
                STARTED_AT,
                TARGET_KEYS_JSON
        );

        // when
        int secondResult = repository.tryStart(
                id,
                STARTED_AT.plusSeconds(60),
                """
                        ["different-key"]
                        """
        );

        // then
        assertEquals(1, firstResult);
        assertEquals(0, secondResult);

        CollectionBatch actual =
                repository.findById(id).orElseThrow();

        assertEquals(
                CollectionExecutionStatus.RUNNING,
                actual.getStatus()
        );

        assertEquals(STARTED_AT, actual.getStartedAt());
        assertEquals(TARGET_KEYS, actual.getTargetInsightKeys());
    }

    @Test
    void 존재하지_않는_Batch의_실행권을_획득할_수_없다() {
        int affectedRows = repository.tryStart(
                UUID.randomUUID(),
                STARTED_AT,
                TARGET_KEYS_JSON
        );

        assertEquals(0, affectedRows);
    }

    @ParameterizedTest
    @EnumSource(
            value = CollectionExecutionStatus.class,
            names = {
                    "SUCCEEDED",
                    "PARTIAL_SUCCESS",
                    "FAILED",
                    "CANCELED"
            }
    )
    void 종료된_Batch의_실행권을_획득할_수_없다(
            CollectionExecutionStatus status
    ) {
        // given
        UUID id = createPendingBatch();

        assertEquals(
                1,
                repository.tryStart(
                        id,
                        STARTED_AT,
                        TARGET_KEYS_JSON
                )
        );

        CollectionBatch batch =
                repository.findById(id).orElseThrow();

        if (status == CollectionExecutionStatus.CANCELED) {
            batch.cancel(COMPLETED_AT);
        } else {
            batch.complete(COMPLETED_AT, status);
        }

        entityManager.flush();
        entityManager.clear();

        // when
        int affectedRows = repository.tryStart(
                id,
                COMPLETED_AT.plusSeconds(1),
                TARGET_KEYS_JSON
        );

        // then
        assertEquals(0, affectedRows);

        CollectionBatch actual =
                repository.findById(id).orElseThrow();

        assertEquals(status, actual.getStatus());
        assertEquals(STARTED_AT, actual.getStartedAt());
        assertEquals(COMPLETED_AT, actual.getCompletedAt());
    }

    @Test
    void 유효하지_않은_실행_상태는_DB에서_거부한다() {
        // given
        UUID id = createPendingBatch();

        // when & then
        assertThrows(
                DataIntegrityViolationException.class,
                () -> jdbcTemplate.update("""
                        UPDATE collection_batch
                        SET status = 'INVALID_STATUS'
                        WHERE id = ?
                        """, id)
        );
    }

    private UUID createPendingBatch() {
        UUID id = UUID.randomUUID();
        int affectedRows = repository.insertIfAbsent(id, "batch-test-" + id, SCHEDULED_AT);
        assertEquals(1, affectedRows);
        return id;
    }
}
