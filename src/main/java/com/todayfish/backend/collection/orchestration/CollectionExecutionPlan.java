package com.todayfish.backend.collection.orchestration;

import com.todayfish.backend.collection.model.JobDefinition;

import java.util.List;

public record CollectionExecutionPlan(
        List<String> targetInsightKeys,
        List<JobDefinition> definitions
) {
    public CollectionExecutionPlan {
        targetInsightKeys = List.copyOf(targetInsightKeys);
        definitions = List.copyOf(definitions);

        if (targetInsightKeys.isEmpty()) {
            throw new IllegalArgumentException(
                    "Target insight keys must not be empty"
            );
        }

        if (definitions.isEmpty()) {
            throw new IllegalArgumentException(
                    "Job definitions must not be empty"
            );
        }

    }
}
