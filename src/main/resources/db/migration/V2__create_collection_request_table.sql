CREATE TABLE collection_request
(
    id               UUID PRIMARY KEY,
    job_id           UUID         NOT NULL,
    request_key      VARCHAR(255) NOT NULL UNIQUE,
    request_params   JSONB        NOT NULL,
    retry_policy_key VARCHAR(255) NOT NULL,
    status           VARCHAR(255) NOT NULL,
    attempt_count    INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ,
    lease_token      UUID,
    lease_until      TIMESTAMPTZ,
    completed_at     TIMESTAMPTZ,
    error_code       VARCHAR(255),

    CONSTRAINT fk_collection_request_job
        FOREIGN KEY (job_id)
            REFERENCES collection_job (id),

    CONSTRAINT ck_collection_request_status
        CHECK (status IN (
                          'PENDING',
                          'RUNNING',
                          'RETRY_PENDING',
                          'SUCCEEDED',
                          'NO_DATA',
                          'EXCLUDED_BY_POLICY',
                          'FAILED_PERMANENT'
            )),

    CONSTRAINT ck_collection_request_attempt_count
        CHECK (attempt_count >= 0),

    CONSTRAINT ck_collection_request_state
        CHECK (
            (
                status = 'PENDING'
                    AND attempt_count = 0
                    AND lease_token IS NULL
                    AND lease_until IS NULL
                    AND next_attempt_at IS NULL
                    AND completed_at IS NULL
                )
                OR
            (
                status = 'RUNNING'
                    AND attempt_count > 0
                    AND lease_token IS NOT NULL
                    AND lease_until IS NOT NULL
                    AND next_attempt_at IS NULL
                    AND completed_at IS NULL
                )
                OR
            (
                status = 'RETRY_PENDING'
                    AND attempt_count > 0
                    AND lease_token IS NULL
                    AND lease_until IS NULL
                    AND next_attempt_at IS NOT NULL
                    AND completed_at IS NULL
                )
                OR
            (
                status IN (
                           'SUCCEEDED',
                           'NO_DATA',
                           'EXCLUDED_BY_POLICY',
                           'FAILED_PERMANENT'
                    )
                    AND lease_token IS NULL
                    AND lease_until IS NULL
                    AND next_attempt_at IS NULL
                    AND completed_at IS NOT NULL
                )
            )
);

CREATE INDEX idx_collection_request_job_id
    ON collection_request (job_id);