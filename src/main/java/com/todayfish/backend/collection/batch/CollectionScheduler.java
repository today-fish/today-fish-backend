package com.todayfish.backend.collection.batch;


import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@ConditionalOnProperty(
        prefix = "collection.batch",
        name = "enabled",
        havingValue = "true"
)
public class CollectionScheduler {
    @Scheduled(
            cron = "${collection.batch.cron}",
            zone = "${collection.batch.zone}"
    )
    public void scheduledDailyCollection() {
        log.info("Daily collection triggered");
        System.out.println("Daily collection triggered");
    }
}
