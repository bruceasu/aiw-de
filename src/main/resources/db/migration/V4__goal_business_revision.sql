-- A wish stays one business item across task retries. Its commercial notes never enter goal_draft.payload.
CREATE TABLE goal_business_revision (
    goal_id VARCHAR(64) NOT NULL REFERENCES goal_draft(id),
    revision BIGINT NOT NULL CHECK (revision > 0),
    actor VARCHAR(256) NOT NULL,
    goal_revision BIGINT NOT NULL CHECK (goal_revision >= 0),
    change_kind VARCHAR(20) NOT NULL CHECK (change_kind IN ('DRAFT','FOLLOW_UP','CONFIRM','WITHDRAW','PAUSE','RESUME')),
    snapshot_json TEXT NOT NULL,
    paused BOOLEAN NOT NULL,
    next_date_ms BIGINT,
    created_ms BIGINT NOT NULL,
    PRIMARY KEY (goal_id, revision)
);

CREATE INDEX goal_business_follow_up ON goal_business_revision(actor,paused,next_date_ms,goal_id);
