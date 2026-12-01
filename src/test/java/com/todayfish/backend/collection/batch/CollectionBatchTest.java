package com.todayfish.backend.collection.batch;

import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.todayfish.backend.collection.model.CollectionExecutionStatus.*;
import static org.junit.jupiter.api.Assertions.*;

class CollectionBatchTest {
    private static final String KEY = "daily:2026-11-27";
    private static final Instant SCHEDULED = Instant.parse("2026-11-26T21:00:00Z");
    private static final Instant STARTED = SCHEDULED.plusSeconds(1);
    private static final Instant COMPLETED = STARTED.plusSeconds(60);
    private static final List<String> TARGETS = List.of("MACKEREL:MONTH", "HAIRTAIL:MONTH");

    private CollectionBatch batch() {
        return CollectionBatch.create(KEY, SCHEDULED);
    }

    private CollectionBatch runningBatch() {
        CollectionBatch batch = batch();
        batch.start(STARTED, TARGETS);
        return batch;
    }

    @Test
    void 배치를_생성하면_대기_상태와_예정_시각을_설정한다() {
        CollectionBatch batch = batch();
        assertAll(() -> assertEquals(KEY, batch.getExecutionKey()),
                () -> assertEquals(SCHEDULED, batch.getScheduledAt()), () -> assertEquals(PENDING, batch.getStatus()),
                () -> assertEquals(PublicationStatus.NOT_PUBLISHED, batch.getPublicationStatus()),
                () -> assertNull(batch.getStartedAt()), () -> assertNull(batch.getCompletedAt()),
                () -> assertNull(batch.getTargetInsightKeys()), () -> assertNull(batch.getPublishedAt()));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "   "})
    void 실행_키가_비어_있으면_배치를_생성할_수_없다(String key) {
        assertThrows(IllegalArgumentException.class, () -> CollectionBatch.create(key, SCHEDULED));
    }

    @Test
    void 예정_시각이_없으면_배치를_생성할_수_없다() {
        assertThrows(NullPointerException.class, () -> CollectionBatch.create(KEY, null));
    }

    @Test
    void 대기_중인_배치를_시작한다() {
        CollectionBatch batch = batch();
        batch.start(STARTED, TARGETS);
        assertAll(() -> assertEquals(RUNNING, batch.getStatus()), () -> assertEquals(STARTED, batch.getStartedAt()),
                () -> assertEquals(TARGETS, batch.getTargetInsightKeys()));
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"RUNNING", "SUCCEEDED", "PARTIAL_SUCCESS", "FAILED", "CANCELED"})
    void 대기_상태가_아니면_배치를_시작할_수_없다(CollectionExecutionStatus status) {
        CollectionBatch batch = status == CANCELED ? batch() : runningBatch();
        if (status == CANCELED) batch.cancel(COMPLETED);
        else if (status != RUNNING) batch.complete(COMPLETED, status);
        Instant previousStart = batch.getStartedAt();
        Instant previousEnd = batch.getCompletedAt();
        List<String> previousTargets = batch.getTargetInsightKeys();
        assertThrows(IllegalStateException.class, () -> batch.start(COMPLETED.plusSeconds(1), List.of("OTHER")));
        assertAll(() -> assertEquals(status, batch.getStatus()), () -> assertEquals(previousStart, batch.getStartedAt()),
                () -> assertEquals(previousEnd, batch.getCompletedAt()),
                () -> assertEquals(previousTargets, batch.getTargetInsightKeys()));
    }

    @Test
    void 시작_시각이_없으면_기존_상태를_유지한다() {
        CollectionBatch batch = batch();
        assertThrows(NullPointerException.class, () -> batch.start(null, TARGETS));
        assertUnstarted(batch);
    }

    @Test
    void 게시_대상이_없으면_기존_상태를_유지한다() {
        CollectionBatch batch = batch();
        assertThrows(NullPointerException.class, () -> batch.start(STARTED, null));
        assertUnstarted(batch);
    }

    @Test
    void 게시_대상에_null이_있으면_기존_상태를_유지한다() {
        CollectionBatch batch = batch();
        assertThrows(NullPointerException.class, () -> batch.start(STARTED, Arrays.asList("A", null)));
        assertUnstarted(batch);
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"SUCCEEDED", "PARTIAL_SUCCESS", "FAILED"})
    void 실행_중인_배치를_종료_상태로_변경한다(CollectionExecutionStatus result) {
        CollectionBatch batch = runningBatch();
        batch.complete(COMPLETED, result);
        assertAll(() -> assertEquals(result, batch.getStatus()), () -> assertEquals(COMPLETED, batch.getCompletedAt()),
                () -> assertEquals(TARGETS, batch.getTargetInsightKeys()),
                () -> assertEquals(PublicationStatus.NOT_PUBLISHED, batch.getPublicationStatus()),
                () -> assertNull(batch.getPublishedAt()));
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"PENDING", "RUNNING", "CANCELED"})
    void 허용되지_않은_완료_상태를_거부한다(CollectionExecutionStatus result) {
        CollectionBatch batch = runningBatch();
        assertThrows(IllegalArgumentException.class, () -> batch.complete(COMPLETED, result));
        assertRunning(batch);
    }

    @Test
    void 완료_결과가_null이면_기존_상태를_유지한다() {
        CollectionBatch batch = runningBatch();
        assertThrows(IllegalArgumentException.class, () -> batch.complete(COMPLETED, null));
        assertRunning(batch);
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"PENDING", "SUCCEEDED", "PARTIAL_SUCCESS", "FAILED", "CANCELED"})
    void 실행_중이_아니면_배치를_완료할_수_없다(CollectionExecutionStatus status) {
        CollectionBatch batch = status == PENDING || status == CANCELED ? batch() : runningBatch();
        if (status == CANCELED) batch.cancel(COMPLETED);
        else if (status != PENDING) batch.complete(COMPLETED, status);
        Instant previousEnd = batch.getCompletedAt();
        assertThrows(IllegalStateException.class, () -> batch.complete(COMPLETED.plusSeconds(1), FAILED));
        assertAll(() -> assertEquals(status, batch.getStatus()), () -> assertEquals(previousEnd, batch.getCompletedAt()));
    }

    @Test
    void 완료_시각이_null이면_기존_상태를_유지한다() {
        CollectionBatch batch = runningBatch();
        assertThrows(NullPointerException.class, () -> batch.complete(null, SUCCEEDED));
        assertRunning(batch);
    }

    @Test
    void 시작_시각보다_빠른_완료_시각을_거부한다() {
        CollectionBatch batch = runningBatch();
        assertThrows(IllegalArgumentException.class, () -> batch.complete(STARTED.minusNanos(1), SUCCEEDED));
        assertRunning(batch);
    }

    @Test
    void 시작과_같거나_늦은_시각에_완료할_수_있다() {
        for (Instant time : new Instant[]{STARTED, STARTED.plusNanos(1)}) {
            CollectionBatch batch = runningBatch();
            batch.complete(time, SUCCEEDED);
            assertAll(() -> assertEquals(SUCCEEDED, batch.getStatus()), () -> assertEquals(time, batch.getCompletedAt()));
        }
    }

    @Test
    void 대기_중인_배치를_취소한다() {
        CollectionBatch batch = batch();
        batch.cancel(COMPLETED);
        assertAll(() -> assertEquals(CANCELED, batch.getStatus()), () -> assertEquals(COMPLETED, batch.getCompletedAt()),
                () -> assertNull(batch.getStartedAt()), () -> assertNull(batch.getTargetInsightKeys()),
                () -> assertEquals(PublicationStatus.NOT_PUBLISHED, batch.getPublicationStatus()),
                () -> assertNull(batch.getPublishedAt()));
    }

    @Test
    void 실행_중인_배치를_취소한다() {
        CollectionBatch batch = runningBatch();
        batch.cancel(COMPLETED);
        assertAll(() -> assertEquals(CANCELED, batch.getStatus()), () -> assertEquals(STARTED, batch.getStartedAt()),
                () -> assertEquals(COMPLETED, batch.getCompletedAt()),
                () -> assertEquals(TARGETS, batch.getTargetInsightKeys()),
                () -> assertEquals(PublicationStatus.NOT_PUBLISHED, batch.getPublicationStatus()),
                () -> assertNull(batch.getPublishedAt()));
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"SUCCEEDED", "PARTIAL_SUCCESS", "FAILED", "CANCELED"})
    void 종료된_배치는_취소할_수_없다(CollectionExecutionStatus status) {
        CollectionBatch batch = status == CANCELED ? batch() : runningBatch();
        if (status == CANCELED) batch.cancel(COMPLETED);
        else batch.complete(COMPLETED, status);
        assertThrows(IllegalStateException.class, () -> batch.cancel(COMPLETED.plusSeconds(1)));
        assertAll(() -> assertEquals(status, batch.getStatus()), () -> assertEquals(COMPLETED, batch.getCompletedAt()),
                () -> assertEquals(PublicationStatus.NOT_PUBLISHED, batch.getPublicationStatus()),
                () -> assertNull(batch.getPublishedAt()));
    }

    @Test
    void 잘못된_취소_시각은_배치를_변경하지_않는다() {
        CollectionBatch batch = runningBatch();
        assertThrows(NullPointerException.class, () -> batch.cancel(null));
        assertThrows(IllegalArgumentException.class, () -> batch.cancel(STARTED.minusNanos(1)));
        assertRunning(batch);
    }

    @Test
    void 시작과_같거나_늦은_시각에_취소할_수_있다() {
        for (Instant time : new Instant[]{STARTED, STARTED.plusNanos(1)}) {
            CollectionBatch batch = runningBatch();
            batch.cancel(time);
            assertAll(() -> assertEquals(CANCELED, batch.getStatus()), () -> assertEquals(time, batch.getCompletedAt()));
        }
    }

    @Test
    void 게시_대상_목록을_방어적으로_복사한다() {
        CollectionBatch batch = batch();
        List<String> targets = new ArrayList<>(TARGETS);
        batch.start(STARTED, targets);
        targets.add("SQUID:MONTH");
        assertEquals(TARGETS, batch.getTargetInsightKeys());
    }

    @Test
    void 반환된_게시_대상_목록을_수정할_수_없다() {
        CollectionBatch batch = runningBatch();
        assertThrows(UnsupportedOperationException.class, () -> batch.getTargetInsightKeys().add("SQUID:MONTH"));
        assertEquals(TARGETS, batch.getTargetInsightKeys());
    }

    @Test
    void 상태_전이_후에도_배치의_실행_식별정보를_유지한다() {
        for (CollectionExecutionStatus result : new CollectionExecutionStatus[]{SUCCEEDED, CANCELED}) {
            CollectionBatch batch = runningBatch();
            if (result == CANCELED) batch.cancel(COMPLETED);
            else batch.complete(COMPLETED, result);
            assertAll(() -> assertEquals(KEY, batch.getExecutionKey()), () -> assertEquals(SCHEDULED, batch.getScheduledAt()));
        }
    }

    private static void assertUnstarted(CollectionBatch batch) {
        assertAll(() -> assertEquals(PENDING, batch.getStatus()), () -> assertNull(batch.getStartedAt()),
                () -> assertNull(batch.getCompletedAt()), () -> assertNull(batch.getTargetInsightKeys()),
                () -> assertEquals(PublicationStatus.NOT_PUBLISHED, batch.getPublicationStatus()),
                () -> assertNull(batch.getPublishedAt()));
    }

    private static void assertRunning(CollectionBatch batch) {
        assertAll(() -> assertEquals(RUNNING, batch.getStatus()), () -> assertEquals(STARTED, batch.getStartedAt()),
                () -> assertNull(batch.getCompletedAt()), () -> assertEquals(TARGETS, batch.getTargetInsightKeys()),
                () -> assertEquals(PublicationStatus.NOT_PUBLISHED, batch.getPublicationStatus()),
                () -> assertNull(batch.getPublishedAt()));
    }
}
