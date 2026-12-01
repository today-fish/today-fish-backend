package com.todayfish.backend.collection.orchestration;

import com.todayfish.backend.collection.model.JobDefinition;

import java.time.Instant;
import java.util.UUID;

public interface CollectionJobExecutor {
    JobExecutionOutcome execute(UUID jobId, JobDefinition definition, Instant scheduledAt);
}
