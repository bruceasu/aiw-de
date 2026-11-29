CREATE TABLE jenkins_delivery_target (
    owner VARCHAR(128) NOT NULL,
    connection_key VARCHAR(64) NOT NULL,
    job_name VARCHAR(100) NOT NULL,
    registered_ms BIGINT NOT NULL,
    PRIMARY KEY (owner, connection_key, job_name)
);

CREATE TABLE jenkins_delivery_operation (
    id VARCHAR(36) PRIMARY KEY,
    owner VARCHAR(128) NOT NULL,
    request_id VARCHAR(36) NOT NULL,
    connection_key VARCHAR(64) NOT NULL,
    job_name VARCHAR(100) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    task_id VARCHAR(128),
    revision VARCHAR(64),
    state VARCHAR(32) NOT NULL,
    queue_id BIGINT,
    build_number BIGINT,
    build_result VARCHAR(24),
    evidence VARCHAR(1000),
    writer_host VARCHAR(255),
    writer_pid BIGINT NOT NULL,
    writer_started_ms BIGINT,
    created_ms BIGINT NOT NULL,
    updated_ms BIGINT NOT NULL,
    UNIQUE (owner, request_id)
);

CREATE UNIQUE INDEX jenkins_delivery_active_job
    ON jenkins_delivery_operation(connection_key, job_name)
    WHERE state IN ('SUBMITTING', 'UNKNOWN', 'QUEUED', 'BUILDING');
CREATE INDEX jenkins_delivery_task ON jenkins_delivery_operation(owner,task_id,created_ms);
CREATE UNIQUE INDEX jenkins_delivery_queue
    ON jenkins_delivery_operation(connection_key,queue_id) WHERE queue_id IS NOT NULL;
