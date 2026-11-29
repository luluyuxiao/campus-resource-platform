ALTER TABLE resource_search_job
    ADD COLUMN attempt_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
    ADD COLUMN attempted_at DATETIME(3) DEFAULT NULL,
    ADD COLUMN failure_code VARCHAR(40) DEFAULT NULL,
    ADD COLUMN failed_at DATETIME(3) DEFAULT NULL,
    ADD COLUMN last_retried_at DATETIME(3) DEFAULT NULL,
    ADD COLUMN last_retried_by BIGINT DEFAULT NULL;

ALTER TABLE resource_search_generation
    ADD COLUMN probe_at DATETIME(3) DEFAULT NULL,
    ADD COLUMN probe_failure_code VARCHAR(40) DEFAULT NULL;
