package com.todayfish.backend.collection.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public final class ExecutionKeyGenerator {
    private static final String VERSION = "v1";
    private static final String DELIMITER = "|";
    private static final int MAX_KEY_LENGTH = 255;

    private ExecutionKeyGenerator() {
    }

    public static String generateBatchKey(
            CollectionSchedule schedule,
            Instant scheduledAt,
            ExecutionPurpose purpose
    ) {
        Objects.requireNonNull(schedule, "schedule");
        Objects.requireNonNull(scheduledAt, "scheduledAt");
        Objects.requireNonNull(purpose, "purpose");
        return generate(
                "batch",
                VERSION,
                schedule.name(),
                scheduledAt.toString(),
                purpose.name()
        );
    }

    public static String generateJobKey(
            UUID batchId,
            JobDefinition definition
    ) {
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(definition, "definition");

        return generate(
                "job",
                VERSION,
                batchId.toString(),
                definition.getCollectionType().name(),
                definition.getProvider().name(),
                definition.getDataset().name(),
                definition.getScope().name()
        );
    }

    private static String generate(String... parts) {
        String key = String.join(DELIMITER, parts);

        if (key.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("Execution key exceeds maximum length");
        }

        return key;
    }
}
