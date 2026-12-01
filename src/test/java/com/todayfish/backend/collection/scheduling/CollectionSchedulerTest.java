package com.todayfish.backend.collection.scheduling;

import com.todayfish.backend.collection.model.JobDefinition;
import com.todayfish.backend.collection.orchestration.CollectionExecutionPlan;
import com.todayfish.backend.collection.orchestration.CollectionExecutionPlanProvider;
import com.todayfish.backend.collection.orchestration.CollectionJobExecutor;
import com.todayfish.backend.collection.orchestration.CollectionOrchestrator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.DateTimeException;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class CollectionSchedulerTest {

    @Mock
    private CollectionOrchestrator orchestrator;

    @Mock
    private CollectionExecutionPlanProvider planProvider;

    @Mock
    private CollectionJobExecutor jobExecutor;

    private static final String CRON = "0 0 6 * * *";
    private static final String ZONE = "Asia/Seoul";

    private static final Instant SCHEDULED_AT = Instant.parse("2026-11-29T21:00:00Z");

    private static final CollectionExecutionPlan PLAN =
            new CollectionExecutionPlan(
                    List.of("key-1", "key-2"),
                    List.of(JobDefinition.AT_PUBLIC_API,
                            JobDefinition.KMI_PUBLIC_API)
            );

    private CollectionScheduler createScheduler(Instant now) {
        return createScheduler(now, CRON);
    }

    private CollectionScheduler createScheduler(Instant now, String cron) {
        return new CollectionScheduler(
                orchestrator,
                planProvider,
                jobExecutor,
                Clock.fixed(now, ZoneOffset.UTC),
                cron,
                ZONE
        );
    }

    @Test
    void 예정_시각에_Orchestrator를_호출한다() {
        CollectionScheduler scheduler = createScheduler(SCHEDULED_AT);
        when(planProvider.create(SCHEDULED_AT))
                .thenReturn(PLAN);

        scheduler.execute();

        verify(orchestrator).execute(
                SCHEDULED_AT,
                PLAN.targetInsightKeys(),
                PLAN.definitions(),
                jobExecutor
        );
    }

    @Test
    void 실행이_지연되어도_해당_시각을_사용한다() {
        CollectionScheduler scheduler = createScheduler(SCHEDULED_AT.plusSeconds(30));

        when(planProvider.create(SCHEDULED_AT))
                .thenReturn(PLAN);

        scheduler.execute();

        verify(orchestrator).execute(
                SCHEDULED_AT,
                PLAN.targetInsightKeys(),
                PLAN.definitions(),
                jobExecutor
        );
    }

    @Test
    void 동일한_회차의_여러_호출은_같은_예정_시각을_사용한다() {
        CollectionScheduler first = createScheduler(
                SCHEDULED_AT.plusSeconds(1)
        );

        CollectionScheduler second = createScheduler(
                SCHEDULED_AT.plusSeconds(10)
        );

        when(planProvider.create(SCHEDULED_AT))
                .thenReturn(PLAN);

        first.execute();
        second.execute();

        verify(orchestrator, times(2)).execute(
                SCHEDULED_AT,
                PLAN.targetInsightKeys(),
                PLAN.definitions(),
                jobExecutor
        );
    }

    @Test
    void 예정_시각_이전에는_배치를_실행하지_않는다() {
        CollectionScheduler scheduler = createScheduler(
                SCHEDULED_AT.minusSeconds(1)
        );

        scheduler.execute();

        verifyNoInteractions(
                planProvider,
                orchestrator,
                jobExecutor
        );
    }

    @Test
    void 변경된_Cron에_따라_예정_시각을_계산한다() {
        Instant scheduledAt = Instant.parse("2026-11-29T22:00:00Z");

        CollectionScheduler scheduler = createScheduler(
                scheduledAt.plusSeconds(5),
                "0 0 7 * * *"
        );

        when(planProvider.create(scheduledAt))
                .thenReturn(PLAN);

        scheduler.execute();

        verify(orchestrator).execute(
                scheduledAt,
                PLAN.targetInsightKeys(),
                PLAN.definitions(),
                jobExecutor
        );
    }

    @Test
    void 하루에_여러_회차를_갖는_Cron은_거부한다() {
        CollectionScheduler scheduler = createScheduler(
                SCHEDULED_AT,
                "0 0 6,7 * * *"
        );

        assertThrows(
                IllegalStateException.class,
                scheduler::execute
        );

        verifyNoInteractions(
                planProvider,
                orchestrator,
                jobExecutor
        );
    }

    @Test
    void 실행_계획_생성에_실패하면_배치를_실행하지_않는다() {
        CollectionScheduler scheduler =
                createScheduler(SCHEDULED_AT);

        IllegalStateException expected =
                new IllegalStateException("Plan creation failed");

        when(planProvider.create(SCHEDULED_AT))
                .thenThrow(expected);

        IllegalStateException actual = assertThrows(
                IllegalStateException.class,
                scheduler::execute
        );

        assertSame(expected, actual);

        verifyNoInteractions(orchestrator, jobExecutor);
    }

    @Test
    void Orchestrator_실행_예외를_호출자에게_전파한다() {
        CollectionScheduler scheduler =
                createScheduler(SCHEDULED_AT);

        when(planProvider.create(SCHEDULED_AT))
                .thenReturn(PLAN);

        IllegalStateException expected =
                new IllegalStateException("Batch execution failed");

        when(orchestrator.execute(
                SCHEDULED_AT,
                PLAN.targetInsightKeys(),
                PLAN.definitions(),
                jobExecutor
        )).thenThrow(expected);

        IllegalStateException actual = assertThrows(
                IllegalStateException.class,
                scheduler::execute
        );

        assertSame(expected, actual);
    }

    @Test
    void 다음_날짜에는_새로운_예정_시각으로_실행한다() {
        Instant nextScheduledAt = SCHEDULED_AT.plusSeconds(24 * 60 * 60);
        CollectionScheduler scheduler = createScheduler(nextScheduledAt.plusSeconds(15));
        when(planProvider.create(nextScheduledAt)).thenReturn(PLAN);

        scheduler.execute();

        verify(orchestrator).execute(nextScheduledAt, PLAN.targetInsightKeys(),
                PLAN.definitions(), jobExecutor);
        verify(planProvider, never()).create(SCHEDULED_AT);
    }

    @Test
    void 실행_계획이_null이면_Orchestrator를_호출하지_않는다() {
        CollectionScheduler scheduler = createScheduler(SCHEDULED_AT);
        when(planProvider.create(SCHEDULED_AT)).thenReturn(null);

        assertThrows(NullPointerException.class, scheduler::execute);

        verifyNoInteractions(orchestrator, jobExecutor);
    }

    @Test
    void 유효하지_않은_Cron은_Scheduler_생성_시_거부한다() {
        assertThrows(IllegalArgumentException.class,
                () -> createScheduler(SCHEDULED_AT, "invalid cron"));
        verifyNoInteractions(planProvider, orchestrator, jobExecutor);
    }

    @Test
    void 유효하지_않은_시간대는_Scheduler_생성_시_거부한다() {
        assertThrows(DateTimeException.class,
                () -> new CollectionScheduler(orchestrator, planProvider, jobExecutor,
                        Clock.fixed(SCHEDULED_AT, ZoneOffset.UTC), CRON, "Invalid/Zone"));
        verifyNoInteractions(planProvider, orchestrator, jobExecutor);
    }
}
