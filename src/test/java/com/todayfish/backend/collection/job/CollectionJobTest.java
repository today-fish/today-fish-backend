package com.todayfish.backend.collection.job;

import com.todayfish.backend.collection.batch.CollectionBatch;
import com.todayfish.backend.collection.model.CollectionExecutionStatus;
import com.todayfish.backend.collection.model.CollectionType;
import com.todayfish.backend.collection.publicapi.model.Dataset;
import com.todayfish.backend.collection.publicapi.model.Provider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;

import static com.todayfish.backend.collection.model.CollectionExecutionStatus.*;
import static org.junit.jupiter.api.Assertions.*;

class CollectionJobTest {
    private static final Instant SCHEDULED = Instant.parse("2026-11-26T21:00:00Z");
    private static final Instant STARTED = SCHEDULED.plusSeconds(1);
    private static final Instant COMPLETED = STARTED.plusSeconds(60);
    private static final String KEY = "daily:2026-11-27:at";

    private CollectionBatch batch() {
        return CollectionBatch.create("daily:2026-11-27", SCHEDULED);
    }

    private CollectionJob job() {
        return CollectionJob.create(batch(), KEY, CollectionType.PUBLIC_API, Provider.AT, Dataset.AT, SCHEDULED);
    }

    private CollectionJob runningJob() {
        CollectionJob job = job();
        job.start(STARTED);
        return job;
    }

    @Test
    void 생성하면_식별정보와_대기_상태를_유지한다() {
        CollectionBatch batch = batch();
        CollectionJob job = CollectionJob.create(batch, KEY, CollectionType.PUBLIC_API, Provider.AT, Dataset.AT, SCHEDULED);
        assertAll(() -> assertSame(batch, job.getBatch()), () -> assertEquals(KEY, job.getExecutionKey()),
                () -> assertEquals(CollectionType.PUBLIC_API, job.getCollectionType()),
                () -> assertEquals(Provider.AT, job.getProvider()), () -> assertEquals(Dataset.AT, job.getDataset()),
                () -> assertEquals(SCHEDULED, job.getScheduledAt()), () -> assertEquals(PENDING, job.getStatus()),
                () -> assertNull(job.getStartedAt()), () -> assertNull(job.getCompletedAt()),
                () -> assertNull(job.getErrorCode()));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "   "})
    void 빈_실행_키로_Job을_생성할_수_없다(String key) {
        assertThrows(IllegalArgumentException.class,
                () -> CollectionJob.create(batch(), key, CollectionType.PUBLIC_API, Provider.AT, Dataset.AT, SCHEDULED));
    }

    @Test
    void 필수_생성_인자가_null이면_Job을_생성할_수_없다() {
        CollectionBatch batch = batch();
        assertAll(
                () -> assertThrows(NullPointerException.class, () -> CollectionJob.create(null, KEY, CollectionType.PUBLIC_API, Provider.AT, Dataset.AT, SCHEDULED)),
                () -> assertThrows(NullPointerException.class, () -> CollectionJob.create(batch, KEY, null, Provider.AT, Dataset.AT, SCHEDULED)),
                () -> assertThrows(NullPointerException.class, () -> CollectionJob.create(batch, KEY, CollectionType.PUBLIC_API, null, Dataset.AT, SCHEDULED)),
                () -> assertThrows(NullPointerException.class, () -> CollectionJob.create(batch, KEY, CollectionType.PUBLIC_API, Provider.AT, null, SCHEDULED)),
                () -> assertThrows(NullPointerException.class, () -> CollectionJob.create(batch, KEY, CollectionType.PUBLIC_API, Provider.AT, Dataset.AT, null)));
    }

    @Test
    void 대기_중인_Job을_시작할_수_있다() {
        CollectionJob job = job();
        job.start(STARTED);
        assertAll(() -> assertEquals(RUNNING, job.getStatus()), () -> assertEquals(STARTED, job.getStartedAt()),
                () -> assertNull(job.getCompletedAt()), () -> assertNull(job.getErrorCode()));
    }

    @Test
    void 시작_시각이_null이면_기존_상태를_유지한다() {
        CollectionJob job = job();
        assertThrows(NullPointerException.class, () -> job.start(null));
        assertAll(() -> assertEquals(PENDING, job.getStatus()), () -> assertNull(job.getStartedAt()),
                () -> assertNull(job.getCompletedAt()));
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"RUNNING", "SUCCEEDED", "PARTIAL_SUCCESS", "FAILED", "CANCELED"})
    void 대기_상태가_아니면_Job을_시작할_수_없다(CollectionExecutionStatus status) {
        CollectionJob job = status == CANCELED ? job() : runningJob();
        if (status == CANCELED) job.cancel(COMPLETED);
        else if (status != RUNNING) job.complete(COMPLETED, status, "OLD");
        Instant previousStart = job.getStartedAt();
        Instant previousEnd = job.getCompletedAt();
        assertThrows(IllegalStateException.class, () -> job.start(COMPLETED.plusSeconds(1)));
        assertAll(() -> assertEquals(status, job.getStatus()), () -> assertEquals(previousStart, job.getStartedAt()),
                () -> assertEquals(previousEnd, job.getCompletedAt()));
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"SUCCEEDED", "PARTIAL_SUCCESS", "FAILED"})
    void 실행_중인_Job을_완료할_수_있다(CollectionExecutionStatus result) {
        CollectionJob job = runningJob();
        job.complete(COMPLETED, result, "E1");
        assertAll(() -> assertEquals(result, job.getStatus()), () -> assertEquals(COMPLETED, job.getCompletedAt()),
                () -> assertEquals("E1", job.getErrorCode()));
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"PENDING", "RUNNING", "CANCELED"})
    void 허용되지_않은_완료_결과는_Job을_변경하지_않는다(CollectionExecutionStatus result) {
        CollectionJob job = runningJob();
        assertThrows(IllegalArgumentException.class, () -> job.complete(COMPLETED, result, "NEW"));
        assertAll(() -> assertEquals(RUNNING, job.getStatus()), () -> assertNull(job.getCompletedAt()),
                () -> assertNull(job.getErrorCode()));
    }

    @Test
    void 완료_결과가_null이면_Job을_변경하지_않는다() {
        CollectionJob job = runningJob();
        assertThrows(IllegalArgumentException.class, () -> job.complete(COMPLETED, null, "NEW"));
        assertAll(() -> assertEquals(RUNNING, job.getStatus()), () -> assertNull(job.getCompletedAt()),
                () -> assertNull(job.getErrorCode()));
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"PENDING", "SUCCEEDED", "PARTIAL_SUCCESS", "FAILED", "CANCELED"})
    void 실행_중이_아니면_Job을_완료할_수_없다(CollectionExecutionStatus status) {
        CollectionJob job = status == PENDING || status == CANCELED ? job() : runningJob();
        if (status == CANCELED) job.cancel(COMPLETED);
        else if (status != PENDING) job.complete(COMPLETED, status, "OLD");
        Instant previousEnd = job.getCompletedAt();
        String previousCode = job.getErrorCode();
        assertThrows(IllegalStateException.class, () -> job.complete(COMPLETED.plusSeconds(1), FAILED, "NEW"));
        assertAll(() -> assertEquals(status, job.getStatus()), () -> assertEquals(previousEnd, job.getCompletedAt()),
                () -> assertEquals(previousCode, job.getErrorCode()));
    }

    @Test
    void 완료_시각이_null이면_Job을_변경하지_않는다() {
        CollectionJob job = runningJob();
        assertThrows(NullPointerException.class, () -> job.complete(null, FAILED, "NEW"));
        assertAll(() -> assertEquals(RUNNING, job.getStatus()), () -> assertNull(job.getCompletedAt()),
                () -> assertNull(job.getErrorCode()));
    }

    @Test
    void 시작_전_완료_시각은_거부하고_기존_값을_유지한다() {
        CollectionJob job = runningJob();
        assertThrows(IllegalArgumentException.class, () -> job.complete(STARTED.minusNanos(1), FAILED, "NEW"));
        assertAll(() -> assertEquals(RUNNING, job.getStatus()), () -> assertNull(job.getCompletedAt()),
                () -> assertNull(job.getErrorCode()));
    }

    @Test
    void 시작과_같거나_늦은_시각에_Job을_완료할_수_있다() {
        for (Instant time : new Instant[]{STARTED, STARTED.plusNanos(1)}) {
            CollectionJob job = runningJob();
            job.complete(time, SUCCEEDED, null);
            assertAll(() -> assertEquals(SUCCEEDED, job.getStatus()), () -> assertEquals(time, job.getCompletedAt()));
        }
    }

    @Test
    void 대기_중인_Job을_취소할_수_있다() {
        CollectionJob job = job();
        job.cancel(COMPLETED);
        assertAll(() -> assertEquals(CANCELED, job.getStatus()), () -> assertNull(job.getStartedAt()),
                () -> assertEquals(COMPLETED, job.getCompletedAt()), () -> assertNull(job.getErrorCode()));
    }

    @Test
    void 실행_중인_Job을_취소해도_시작_시각을_유지한다() {
        CollectionJob job = runningJob();
        job.cancel(COMPLETED);
        assertAll(() -> assertEquals(CANCELED, job.getStatus()), () -> assertEquals(STARTED, job.getStartedAt()),
                () -> assertEquals(COMPLETED, job.getCompletedAt()));
    }

    @ParameterizedTest
    @EnumSource(value = CollectionExecutionStatus.class, names = {"SUCCEEDED", "PARTIAL_SUCCESS", "FAILED", "CANCELED"})
    void 종료된_Job은_다시_취소할_수_없다(CollectionExecutionStatus status) {
        CollectionJob job = status == CANCELED ? job() : runningJob();
        if (status == CANCELED) job.cancel(COMPLETED);
        else job.complete(COMPLETED, status, "OLD");
        assertThrows(IllegalStateException.class, () -> job.cancel(COMPLETED.plusSeconds(1)));
        assertAll(() -> assertEquals(status, job.getStatus()), () -> assertEquals(COMPLETED, job.getCompletedAt()),
                () -> assertEquals(status == CANCELED ? null : "OLD", job.getErrorCode()));
    }

    @Test
    void 잘못된_취소_시각은_Job을_변경하지_않는다() {
        CollectionJob job = runningJob();
        assertThrows(NullPointerException.class, () -> job.cancel(null));
        assertThrows(IllegalArgumentException.class, () -> job.cancel(STARTED.minusNanos(1)));
        assertAll(() -> assertEquals(RUNNING, job.getStatus()), () -> assertEquals(STARTED, job.getStartedAt()),
                () -> assertNull(job.getCompletedAt()), () -> assertNull(job.getErrorCode()));
    }

    @Test
    void 시작과_같거나_늦은_시각에_Job을_취소할_수_있다() {
        for (Instant time : new Instant[]{STARTED, STARTED.plusNanos(1)}) {
            CollectionJob job = runningJob();
            job.cancel(time);
            assertAll(() -> assertEquals(CANCELED, job.getStatus()), () -> assertEquals(time, job.getCompletedAt()));
        }
    }

    @Test
    void 상태_전이_후에도_Job의_식별정보를_유지한다() {
        for (CollectionExecutionStatus result : new CollectionExecutionStatus[]{SUCCEEDED, CANCELED}) {
            CollectionBatch batch = batch();
            CollectionJob job = CollectionJob.create(batch, KEY, CollectionType.PUBLIC_API, Provider.AT, Dataset.AT, SCHEDULED);
            job.start(STARTED);
            if (result == CANCELED) job.cancel(COMPLETED);
            else job.complete(COMPLETED, result, null);
            assertAll(() -> assertSame(batch, job.getBatch()), () -> assertEquals(KEY, job.getExecutionKey()),
                    () -> assertEquals(CollectionType.PUBLIC_API, job.getCollectionType()),
                    () -> assertEquals(Provider.AT, job.getProvider()), () -> assertEquals(Dataset.AT, job.getDataset()),
                    () -> assertEquals(SCHEDULED, job.getScheduledAt()));
        }
    }
}
