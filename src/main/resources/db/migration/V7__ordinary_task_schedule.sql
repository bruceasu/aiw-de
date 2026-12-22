CREATE TABLE ordinary_task_schedule (
    id VARCHAR(36) PRIMARY KEY,
    actor VARCHAR(256) NOT NULL,
    owner_authority VARCHAR(64) NOT NULL,
    name VARCHAR(160) NOT NULL,
    prompt TEXT NOT NULL,
    skill_ref VARCHAR(96),
    frequency VARCHAR(8) NOT NULL CHECK (frequency IN ('ONCE', 'DAILY', 'WEEKLY')),
    weekday INTEGER,
    local_time VARCHAR(32) NOT NULL,
    time_zone VARCHAR(100) NOT NULL,
    state VARCHAR(12) NOT NULL CHECK (state IN ('ACTIVE', 'COMPLETED', 'CANCELLED', 'BLOCKED')),
    next_run_ms BIGINT,
    last_run_ms BIGINT,
    last_task_id VARCHAR(128),
    blocked_reason VARCHAR(48),
    created_ms BIGINT NOT NULL,
    CHECK ((frequency = 'WEEKLY' AND weekday IS NOT NULL AND weekday BETWEEN 1 AND 7)
        OR (frequency <> 'WEEKLY' AND weekday IS NULL)),
    CHECK ((state = 'ACTIVE' AND next_run_ms IS NOT NULL) OR (state <> 'ACTIVE' AND next_run_ms IS NULL))
);

CREATE INDEX ordinary_task_schedule_due ON ordinary_task_schedule (state, next_run_ms, id);
CREATE INDEX ordinary_task_schedule_owner ON ordinary_task_schedule (actor, created_ms, id);
