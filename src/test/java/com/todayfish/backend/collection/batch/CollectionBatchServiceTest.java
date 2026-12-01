package com.todayfish.backend.collection.batch;

import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.collection.model.CollectionSchedule;
import com.todayfish.backend.collection.model.ExecutionPurpose;
import com.todayfish.backend.config.TestcontainersConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
@Import({
        TestcontainersConfig.class,
        CollectionBatchService.class
})
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class CollectionBatchServiceTest {
    @Autowired
    private CollectionBatchService service;
    @Autowired
    private CollectionBatchRepository repository;

    private static final AtomicLong NEXT_DAY = new AtomicLong();

    private final Instant scheduledAt = Instant.parse("2026-11-29T21:00:00Z")
            .plusSeconds(NEXT_DAY.getAndIncrement() * 86_400);
    private final Instant startedAt = scheduledAt.plusSeconds(1);
    private final Instant completedAt = startedAt.plusSeconds(10);

    private static final List<String> TARGET_KEYS = List.of("key-1", "key-2");

    private final Set<UUID> createdBatchIds = new HashSet<>();

    @AfterEach
    void tearDown() {
        createdBatchIds.forEach(repository::deleteById);
    }

    private UUID createBatch() {
        return createBatch(scheduledAt);
    }

    private UUID createBatch(Instant requestedScheduledAt) {
        UUID id = service.getOrCreate(
                CollectionSchedule.DAILY_COLLECTION,
                requestedScheduledAt,
                ExecutionPurpose.REGULAR
        );
        createdBatchIds.add(id);
        return id;
    }

    private UUID createRunningBatch() {
        UUID id = createBatch();
        assertTrue(service.tryStart(id, startedAt, TARGET_KEYS));
        return id;
    }

    private CollectionBatch findBatch(UUID id) {
        return repository.findById(id).orElseThrow();
    }

    @Test
    void 신규_실행_조건이면_Batch를_생성한다() {
        UUID id = createBatch();

        CollectionBatch batch = findBatch(id);

        assertAll(
                () -> assertEquals(id, batch.getId()),
                () -> assertEquals(scheduledAt, batch.getScheduledAt()),
                () -> assertEquals(
                        CollectionExecutionStatus.PENDING, batch.getStatus()
                ),
                () -> assertEquals(
                        PublicationStatus.NOT_PUBLISHED, batch.getPublicationStatus()
                )
        );
    }

    @Test
    void 동일한_실행_조건이면_기존_Batch_ID를_반환한다() {
        UUID firstId = createBatch();
        UUID secondId = createBatch();

        assertEquals(firstId, secondId);
    }

    @Test
    void 종료된_Batch를_다시_요청해도_기존_결과를_유지한다() {
        UUID firstId = createRunningBatch();

        service.complete(firstId, completedAt, CollectionExecutionStatus.SUCCEEDED);

        UUID secondId = createBatch();
        CollectionBatch batch = findBatch(secondId);

        assertAll(
                () -> assertEquals(firstId, secondId),
                () -> assertEquals(CollectionExecutionStatus.SUCCEEDED, batch.getStatus()),
                () -> assertEquals(completedAt, batch.getCompletedAt()),
                () -> assertEquals(TARGET_KEYS, batch.getTargetInsightKeys())
        );
    }

    @Test
    void PENDING_Batch의_실행권을_획득한다() {
        UUID id = createBatch();

        boolean acquired = service.tryStart(
                id,
                startedAt,
                TARGET_KEYS
        );

        CollectionBatch batch = findBatch(id);

        assertAll(
                () -> assertTrue(acquired),
                () -> assertEquals(
                        CollectionExecutionStatus.RUNNING,
                        batch.getStatus()
                ),
                () -> assertEquals(startedAt, batch.getStartedAt()),
                () -> assertEquals(TARGET_KEYS, batch.getTargetInsightKeys())
        );
    }

    @Test
    void 이미_실행중인_Batch는_실행권을_다시_획득하지_못한다() {
        UUID id = createRunningBatch();

        boolean acquired = service.tryStart(
                id,
                startedAt.plusSeconds(60),
                List.of("different-key")
        );

        CollectionBatch batch = findBatch(id);

        assertAll(
                () -> assertFalse(acquired),
                () -> assertEquals(startedAt, batch.getStartedAt()),
                () -> assertEquals(TARGET_KEYS, batch.getTargetInsightKeys())
        );
    }

    @Test
    void 존재하지_않는_Batch는_실행권을_획득하지_못한다() {
        assertFalse(
                service.tryStart(
                        UUID.randomUUID(),
                        startedAt,
                        TARGET_KEYS
                )
        );
    }

    @ParameterizedTest
    @EnumSource(
            value = CollectionExecutionStatus.class,
            names = {
                    "SUCCEEDED",
                    "PARTIAL_SUCCESS",
                    "FAILED"
            }
    )
    void RUNNING_Batch의_실행_결과를_저장한다(
            CollectionExecutionStatus result
    ) {
        UUID id = createRunningBatch();

        service.complete(id, completedAt, result);

        CollectionBatch batch = findBatch(id);

        assertAll(
                () -> assertEquals(result, batch.getStatus()),
                () -> assertEquals(startedAt, batch.getStartedAt()),
                () -> assertEquals(completedAt, batch.getCompletedAt()),
                () -> assertEquals(
                        PublicationStatus.NOT_PUBLISHED,
                        batch.getPublicationStatus()
                )
        );
    }

    @Test
    void PENDING_Batch는_완료할_수_없다() {
        UUID id = createBatch();

        assertThrows(
                IllegalStateException.class,
                () -> service.complete(
                        id,
                        completedAt,
                        CollectionExecutionStatus.SUCCEEDED
                )
        );

        CollectionBatch batch = findBatch(id);

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.PENDING,
                        batch.getStatus()
                ),
                () -> assertNull(batch.getCompletedAt())
        );
    }

    @Test
    void RUNNING_Batch를_취소한다() {
        UUID id = createRunningBatch();

        service.cancel(id, completedAt);

        CollectionBatch batch = findBatch(id);

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.CANCELED,
                        batch.getStatus()
                ),
                () -> assertEquals(startedAt, batch.getStartedAt()),
                () -> assertEquals(completedAt, batch.getCompletedAt())
        );
    }

    @Test
    void 완료된_Batch는_취소할_수_없다() {
        UUID id = createRunningBatch();

        service.complete(
                id,
                completedAt,
                CollectionExecutionStatus.SUCCEEDED
        );

        assertThrows(
                IllegalStateException.class,
                () -> service.cancel(
                        id,
                        completedAt.plusSeconds(10)
                )
        );

        CollectionBatch batch = findBatch(id);

        assertAll(
                () -> assertEquals(
                        CollectionExecutionStatus.SUCCEEDED,
                        batch.getStatus()
                ),
                () -> assertEquals(completedAt, batch.getCompletedAt())
        );
    }

    @Test
    void 다른_예정_실행_시각은_별도_Batch를_생성한다() {
        UUID firstId = createBatch();
        UUID secondId = createBatch(scheduledAt.plusSeconds(86_400));

        assertAll(
                () -> assertNotEquals(firstId, secondId),
                () -> assertEquals(scheduledAt, findBatch(firstId).getScheduledAt()),
                () -> assertEquals(scheduledAt.plusSeconds(86_400), findBatch(secondId).getScheduledAt())
        );
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class,
            names = {"SUCCEEDED", "PARTIAL_SUCCESS", "FAILED", "CANCELED"})
    void 종료된_Batch는_실행권을_다시_획득하지_못한다(CollectionExecutionStatus result) {
        UUID id = createRunningBatch();
        if (result == CollectionExecutionStatus.CANCELED) {
            service.cancel(id, completedAt);
        } else {
            service.complete(id, completedAt, result);
        }

        boolean acquired = service.tryStart(id, completedAt.plusSeconds(1), List.of("different-key"));
        CollectionBatch batch = findBatch(id);

        assertAll(
                () -> assertFalse(acquired),
                () -> assertEquals(result, batch.getStatus()),
                () -> assertEquals(startedAt, batch.getStartedAt()),
                () -> assertEquals(completedAt, batch.getCompletedAt()),
                () -> assertEquals(TARGET_KEYS, batch.getTargetInsightKeys())
        );
    }

    @Test
    void 잘못된_게시_대상은_실행권을_획득하지_않는다() {
        UUID id = createBatch();

        assertThrows(NullPointerException.class, () -> service.tryStart(id, startedAt, null));
        assertThrows(NullPointerException.class,
                () -> service.tryStart(id, startedAt, Arrays.asList("key-1", null)));

        CollectionBatch batch = findBatch(id);
        assertAll(
                () -> assertEquals(CollectionExecutionStatus.PENDING, batch.getStatus()),
                () -> assertNull(batch.getStartedAt()),
                () -> assertNull(batch.getTargetInsightKeys())
        );
    }

    @Test
    void 완료_요청이_실패하면_DB의_실행_상태를_유지한다() {
        UUID id = createRunningBatch();

        assertThrows(IllegalArgumentException.class,
                () -> service.complete(id, completedAt, CollectionExecutionStatus.CANCELED));
        assertThrows(IllegalArgumentException.class,
                () -> service.complete(id, startedAt.minusNanos(1), CollectionExecutionStatus.SUCCEEDED));

        CollectionBatch batch = findBatch(id);
        assertAll(
                () -> assertEquals(CollectionExecutionStatus.RUNNING, batch.getStatus()),
                () -> assertEquals(startedAt, batch.getStartedAt()),
                () -> assertNull(batch.getCompletedAt()),
                () -> assertEquals(TARGET_KEYS, batch.getTargetInsightKeys())
        );
    }

    @Test
    void 대기_중인_Batch를_취소하고_종료_시각을_저장한다() {
        UUID id = createBatch();

        service.cancel(id, completedAt);

        CollectionBatch batch = findBatch(id);
        assertAll(
                () -> assertEquals(CollectionExecutionStatus.CANCELED, batch.getStatus()),
                () -> assertNull(batch.getStartedAt()),
                () -> assertEquals(completedAt, batch.getCompletedAt())
        );
    }

    @Test
    void 존재하지_않는_Batch는_완료하거나_취소할_수_없다() {
        UUID missingId = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class,
                () -> service.complete(missingId, completedAt, CollectionExecutionStatus.SUCCEEDED));
        assertThrows(IllegalArgumentException.class, () -> service.cancel(missingId, completedAt));
        assertFalse(repository.existsById(missingId));
    }
}
