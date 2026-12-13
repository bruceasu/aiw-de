-- Only keyed external submissions have a receipt. Keep it independently of task edits.
CREATE TABLE external_workflow_receipt (
    run_id VARCHAR(64) PRIMARY KEY,
    workflow_id VARCHAR(64) NOT NULL,
    entry_kind VARCHAR(8) NOT NULL CHECK (entry_kind IN ('REQUEST','RUN')),
    event_digest VARCHAR(64) NOT NULL,
    request_digest VARCHAR(64) NOT NULL,
    steps_digest VARCHAR(64),
    created_ms BIGINT NOT NULL,
    UNIQUE (workflow_id, entry_kind, event_digest)
);
