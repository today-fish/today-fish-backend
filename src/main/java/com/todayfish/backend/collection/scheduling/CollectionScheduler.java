package com.todayfish.backend.collection.scheduling;


import com.todayfish.backend.collection.orchestration.CollectionExecutionPlan;
import com.todayfish.backend.collection.orchestration.CollectionExecutionPlanProvider;
import com.todayfish.backend.collection.orchestration.CollectionJobExecutor;
import com.todayfish.backend.collection.orchestration.CollectionOrchestrator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

@Component
@Slf4j
@ConditionalOnProperty(
        prefix = "collection.batch",
        name = "enabled",
        havingValue = "true"
)
public class CollectionScheduler {

    private final CollectionOrchestrator orchestrator;
    private final CollectionExecutionPlanProvider planProvider;
    private final CollectionJobExecutor jobExecutor;
    private final Clock clock;

    private final CronExpression cronExpression;
    private final ZoneId zoneId;

    public CollectionScheduler(
            CollectionOrchestrator orchestrator,
            CollectionExecutionPlanProvider planProvider,
            CollectionJobExecutor jobExecutor,
            Clock clock,
            @Value("${collection.batch.cron}") String cron,
            @Value("${collection.batch.zone}") String zone
    ) {
        this.orchestrator = orchestrator;
        this.planProvider = planProvider;
        this.jobExecutor = jobExecutor;
        this.clock = clock;

        this.cronExpression = CronExpression.parse(cron);
        this.zoneId = ZoneId.of(zone);
    }


    @Scheduled(
            cron = "${collection.batch.cron}",
            zone = "${collection.batch.zone}"
    )
    public void execute() {
        ZonedDateTime now = clock.instant().atZone(zoneId);

        ZonedDateTime scheduled = resolveScheduledTime(now);

        if (scheduled == null || scheduled.isAfter(now)) {
            log.warn("No eligible collection schedule. now={}", now);
            return;
        }

        Instant scheduledAt = scheduled.toInstant();
        CollectionExecutionPlan plan = planProvider.create(scheduledAt);

        log.info("Collection batch triggered. scheduledAt={}", scheduledAt);

        orchestrator.execute(scheduledAt, plan.targetInsightKeys(), plan.definitions(), jobExecutor);
    }

    private ZonedDateTime resolveScheduledTime(ZonedDateTime now) {
        ZonedDateTime dayStart = now.toLocalDate().atStartOfDay(zoneId);
        ZonedDateTime scheduled = cronExpression.next(dayStart.minusNanos(1));

        if (scheduled == null || !scheduled.toLocalDate().equals(now.toLocalDate())) {
            return null;
        }

        ZonedDateTime next = cronExpression.next(scheduled);

        if (next != null && next.toLocalDate().equals(now.toLocalDate())) {
            throw new IllegalStateException(
                    "Only one collection schedule per day is supported"
            );
        }

        return scheduled;
    }
}
