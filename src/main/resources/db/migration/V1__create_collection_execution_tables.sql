CREATE TABLE collection_batch (
    id                  UUID PRIMARY KEY,
    execution_key       VARCHAR(255) NOT NULL,
    scheduled_at        TIMESTAMPTZ  NOT NULL,
    started_at          TIMESTAMPTZ,
    completed_at        TIMESTAMPTZ,
    status              VARCHAR(255) NOT NULL,
    target_insight_keys JSONB,
    publication_status  VARCHAR(255) NOT NULL,
    published_at        TIMESTAMPTZ,

    CONSTRAINT uk_collection_batch_execution_key
        UNIQUE (execution_key),

    CONSTRAINT ck_collection_batch_status
        CHECK (status IN (
                          'PENDING',
                          'RUNNING',
                          'SUCCEEDED',
                          'PARTIAL_SUCCESS',
                          'FAILED',
                          'CANCELED'
            )),

    CONSTRAINT ck_collection_batch_publication_status
        CHECK (publication_status IN (
                                      'NOT_PUBLISHED',
                                      'PUBLISHED'
            )),

    CONSTRAINT ck_collection_batch_execution_time
        CHECK (
            started_at IS NULL
                OR completed_at IS NULL
                OR completed_at >= started_at
            ),
    CONSTRAINT ck_collection_batch_lifecycle
        CHECK (
            (status = 'PENDING'
                AND started_at IS NULL
                AND completed_at IS NULL)
                OR
            (status = 'RUNNING'
                AND started_at IS NOT NULL
                AND completed_at IS NULL)
                OR
            (status IN ('SUCCEEDED', 'PARTIAL_SUCCESS', 'FAILED')
                AND started_at IS NOT NULL
                AND completed_at IS NOT NULL)
                OR
            (status = 'CANCELED'
                AND completed_at IS NOT NULL)
            )
);

CREATE TABLE collection_job (
    id              UUID PRIMARY KEY,
    batch_id        UUID         NOT NULL,
    execution_key   VARCHAR(255) NOT NULL,
    collection_type VARCHAR(255) NOT NULL,
    provider        VARCHAR(255) NOT NULL,
    dataset         VARCHAR(255) NOT NULL,
    status          VARCHAR(255) NOT NULL,
    scheduled_at    TIMESTAMPTZ  NOT NULL,
    started_at      TIMESTAMPTZ,
    completed_at    TIMESTAMPTZ,
    error_code      VARCHAR(255),

    CONSTRAINT fk_collection_job_batch
        FOREIGN KEY (batch_id)
            REFERENCES collection_batch (id),

    CONSTRAINT uk_collection_job_execution_key
        UNIQUE (execution_key),

    CONSTRAINT ck_collection_job_type
        CHECK (collection_type IN (
                                   'PUBLIC_API',
                                   'PUBLICATION',
                                   'NEWS'
            )),

    CONSTRAINT ck_collection_job_status
        CHECK (status IN (
                          'PENDING',
                          'RUNNING',
                          'SUCCEEDED',
                          'PARTIAL_SUCCESS',
                          'FAILED',
                          'CANCELED'
            )),

    CONSTRAINT ck_collection_job_execution_time
        CHECK (
            started_at IS NULL
                OR completed_at IS NULL
                OR completed_at >= started_at
            ),
    CONSTRAINT ck_collection_job_lifecycle
        CHECK (
            (status = 'PENDING'
                AND started_at IS NULL
                AND completed_at IS NULL)
                OR
            (status = 'RUNNING'
                AND started_at IS NOT NULL
                AND completed_at IS NULL)
                OR
            (status IN ('SUCCEEDED', 'PARTIAL_SUCCESS', 'FAILED')
                AND started_at IS NOT NULL
                AND completed_at IS NOT NULL)
                OR
            (status = 'CANCELED'
                AND completed_at IS NOT NULL)
            )
);

CREATE INDEX idx_collection_job_batch_id
    ON collection_job (batch_id);