CREATE TABLE issue (
    thread_id VARCHAR(36) PRIMARY KEY REFERENCES discussion_thread(id),
    state VARCHAR(24) NOT NULL CHECK (state IN ('OPEN', 'NEEDS_DECISION', 'DONE')),
    next_step TEXT,
    creation_digest VARCHAR(64) NOT NULL,
    decision TEXT,
    revision BIGINT NOT NULL DEFAULT 0
);

CREATE TABLE issue_task (
    issue_id VARCHAR(36) NOT NULL REFERENCES issue(thread_id),
    task_id VARCHAR(128) NOT NULL REFERENCES work_task(id) ON DELETE CASCADE,
    PRIMARY KEY (issue_id, task_id),
    UNIQUE (task_id)
);

CREATE TABLE issue_agent_receipt (
    owner_id VARCHAR(64) NOT NULL,
    agent_id VARCHAR(128) NOT NULL,
    request_id VARCHAR(36) NOT NULL,
    request_digest VARCHAR(64) NOT NULL,
    issue_id VARCHAR(36) NOT NULL REFERENCES issue(thread_id),
    PRIMARY KEY (owner_id, agent_id, request_id)
);
