package com.todayfish.backend.collection.orchestration;

import java.time.Instant;

public interface CollectionExecutionPlanProvider {
    CollectionExecutionPlan create(Instant scheduledAt);
}
