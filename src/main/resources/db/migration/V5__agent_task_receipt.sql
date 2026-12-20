CREATE TABLE agent_task_receipt (
    instance_id VARCHAR(64) NOT NULL,
    owner_id VARCHAR(64) NOT NULL,
    agent_id VARCHAR(128) NOT NULL,
    request_id VARCHAR(36) NOT NULL,
    request_digest VARCHAR(64) NOT NULL,
    task_id VARCHAR(128) NOT NULL UNIQUE,
    permission_id VARCHAR(128) NOT NULL REFERENCES authority_action_permission(id),
    created_ms BIGINT NOT NULL,
    PRIMARY KEY (instance_id, owner_id, agent_id, request_id)
);
