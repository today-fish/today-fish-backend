package com.todayfish.backend.collection.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionKeyGeneratorTest {

    private static final UUID BATCH_ID =
            UUID.fromString("550e8400-e29b-41d4-a716-446655440000");

    private static final Instant SCHEDULED_AT =
            Instant.parse("2026-11-29T21:00:00Z");

    // Batch 실행 키 생성 검증

    @Test
    void Batch_실행_키는_정의된_형식을_따른다() {
        String key = ExecutionKeyGenerator.generateBatchKey(
                CollectionSchedule.DAILY_COLLECTION,
                SCHEDULED_AT,
                ExecutionPurpose.REGULAR
        );

        assertEquals(
                "batch|v1|DAILY_COLLECTION|2026-11-29T21:00:00Z|REGULAR",
                key
        );
    }

    @Test
    void 동일한_Batch_실행_조건은_동일한_키를_생성한다() {
        String first = ExecutionKeyGenerator.generateBatchKey(
                CollectionSchedule.DAILY_COLLECTION,
                SCHEDULED_AT,
                ExecutionPurpose.REGULAR
        );

        String second = ExecutionKeyGenerator.generateBatchKey(
                CollectionSchedule.DAILY_COLLECTION,
                SCHEDULED_AT,
                ExecutionPurpose.REGULAR
        );

        assertEquals(first, second);
    }

    @Test
    void 예정_실행_시각이_다르면_다른_Batch_키를_생성한다() {
        String first = ExecutionKeyGenerator.generateBatchKey(
                CollectionSchedule.DAILY_COLLECTION,
                SCHEDULED_AT,
                ExecutionPurpose.REGULAR
        );

        String second = ExecutionKeyGenerator.generateBatchKey(
                CollectionSchedule.DAILY_COLLECTION,
                SCHEDULED_AT.plusSeconds(86400),
                ExecutionPurpose.REGULAR
        );

        assertNotEquals(first, second);
    }

    @Test
    void 예정_실행_시각이_1나노초_달라도_다른_Batch_키를_생성한다() {
        String first = ExecutionKeyGenerator.generateBatchKey(
                CollectionSchedule.DAILY_COLLECTION, SCHEDULED_AT, ExecutionPurpose.REGULAR);
        String second = ExecutionKeyGenerator.generateBatchKey(
                CollectionSchedule.DAILY_COLLECTION, SCHEDULED_AT.plusNanos(1), ExecutionPurpose.REGULAR);

        assertNotEquals(first, second);
    }

    @Test
    void 타임존_표현이_달라도_동일한_시각이면_동일한_Batch_키를_생성한다() {
        Instant utc = Instant.parse("2026-11-29T21:00:00Z");

        Instant kst = OffsetDateTime
                .parse("2026-11-30T06:00:00+09:00")
                .toInstant();

        String first = ExecutionKeyGenerator.generateBatchKey(
                CollectionSchedule.DAILY_COLLECTION,
                utc,
                ExecutionPurpose.REGULAR
        );

        String second = ExecutionKeyGenerator.generateBatchKey(
                CollectionSchedule.DAILY_COLLECTION,
                kst,
                ExecutionPurpose.REGULAR
        );

        assertEquals(first, second);
    }

    // Job 실행 키 생성 검증

    @Test
    void AT_Job_실행_키는_정의된_형식을_따른다() {
        String key = ExecutionKeyGenerator.generateJobKey(
                BATCH_ID,
                JobDefinition.AT_PUBLIC_API
        );

        assertEquals(
                "job|v1|550e8400-e29b-41d4-a716-446655440000"
                        + "|PUBLIC_API|AT|AT|DATASET_ALL",
                key
        );
    }

    @Test
    void KMI_Job_실행_키는_정의된_형식을_따른다() {
        String key = ExecutionKeyGenerator.generateJobKey(
                BATCH_ID,
                JobDefinition.KMI_PUBLIC_API
        );

        assertEquals(
                "job|v1|550e8400-e29b-41d4-a716-446655440000"
                        + "|PUBLIC_API|KMI|KMI|DATASET_ALL",
                key
        );
    }

    @ParameterizedTest
    @EnumSource(JobDefinition.class)
    void 동일한_Job_실행_조건은_동일한_키를_생성한다(
            JobDefinition definition
    ) {
        String first = ExecutionKeyGenerator.generateJobKey(
                BATCH_ID,
                definition
        );

        String second = ExecutionKeyGenerator.generateJobKey(
                BATCH_ID,
                definition
        );

        assertEquals(first, second);
    }

    @ParameterizedTest
    @EnumSource(JobDefinition.class)
    void 부모_Batch가_다르면_다른_Job_키를_생성한다(
            JobDefinition definition
    ) {
        UUID otherBatchId = UUID.fromString(
                "550e8400-e29b-41d4-a716-446655440001"
        );

        String first = ExecutionKeyGenerator.generateJobKey(
                BATCH_ID,
                definition
        );

        String second = ExecutionKeyGenerator.generateJobKey(
                otherBatchId,
                definition
        );

        assertNotEquals(first, second);
    }

    @Test
    void 동일한_Batch의_모든_JobDefinition은_고유한_실행_키를_생성한다() {
        Set<String> keys = new HashSet<>();

        for (JobDefinition definition : JobDefinition.values()) {
            String key = ExecutionKeyGenerator.generateJobKey(
                    BATCH_ID,
                    definition
            );

            assertTrue(
                    keys.add(key),
                    () -> "중복 실행 키 발생: "
                            + definition.name()
                            + ", key=" + key
            );
        }
    }

    // 키 유형 및 길이 검증

    @ParameterizedTest
    @EnumSource(JobDefinition.class)
    void Batch와_Job의_실행_키는_서로_다르다(
            JobDefinition definition
    ) {
        String batchKey = ExecutionKeyGenerator.generateBatchKey(
                CollectionSchedule.DAILY_COLLECTION,
                SCHEDULED_AT,
                ExecutionPurpose.REGULAR
        );

        String jobKey = ExecutionKeyGenerator.generateJobKey(
                BATCH_ID,
                definition
        );

        assertNotEquals(batchKey, jobKey);
    }

    @Test
    void 모든_Batch_실행_키는_DB_컬럼의_최대_길이를_초과하지_않는다() {
        for (CollectionSchedule schedule : CollectionSchedule.values()) {
            for (ExecutionPurpose purpose : ExecutionPurpose.values()) {
                String key = ExecutionKeyGenerator.generateBatchKey(
                        schedule,
                        SCHEDULED_AT,
                        purpose
                );

                assertTrue(
                        key.length() <= 255,
                        () -> "최대 길이 초과: " + key
                );
            }
        }
    }

    @ParameterizedTest
    @EnumSource(JobDefinition.class)
    void 모든_Job_실행_키는_DB_컬럼의_최대_길이를_초과하지_않는다(
            JobDefinition definition
    ) {
        String key = ExecutionKeyGenerator.generateJobKey(
                BATCH_ID,
                definition
        );

        assertTrue(
                key.length() <= 255,
                () -> "최대 길이 초과: " + key
        );
    }

    // 필수 입력값 검증

    @Test
    void Batch_스케줄이_null이면_예외가_발생한다() {
        assertThrows(
                NullPointerException.class,
                () -> ExecutionKeyGenerator.generateBatchKey(
                        null,
                        SCHEDULED_AT,
                        ExecutionPurpose.REGULAR
                )
        );
    }

    @Test
    void Batch_예정_실행_시각이_null이면_예외가_발생한다() {
        assertThrows(
                NullPointerException.class,
                () -> ExecutionKeyGenerator.generateBatchKey(
                        CollectionSchedule.DAILY_COLLECTION,
                        null,
                        ExecutionPurpose.REGULAR
                )
        );
    }

    @Test
    void Batch_실행_목적이_null이면_예외가_발생한다() {
        assertThrows(
                NullPointerException.class,
                () -> ExecutionKeyGenerator.generateBatchKey(
                        CollectionSchedule.DAILY_COLLECTION,
                        SCHEDULED_AT,
                        null
                )
        );
    }

    @Test
    void Job의_Batch_ID가_null이면_예외가_발생한다() {
        assertThrows(
                NullPointerException.class,
                () -> ExecutionKeyGenerator.generateJobKey(
                        null,
                        JobDefinition.AT_PUBLIC_API
                )
        );
    }

    @Test
    void JobDefinition이_null이면_예외가_발생한다() {
        assertThrows(
                NullPointerException.class,
                () -> ExecutionKeyGenerator.generateJobKey(
                        BATCH_ID,
                        null
                )
        );
    }
}
