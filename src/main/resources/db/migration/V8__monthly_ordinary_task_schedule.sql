CREATE TABLE ordinary_task_schedule_monthly (
    id VARCHAR(36) PRIMARY KEY,
    actor VARCHAR(256) NOT NULL,
    owner_authority VARCHAR(64) NOT NULL,
    name VARCHAR(160) NOT NULL,
    prompt TEXT NOT NULL,
    skill_ref VARCHAR(96),
    frequency VARCHAR(8) NOT NULL CHECK (frequency IN ('ONCE', 'DAILY', 'WEEKLY', 'MONTHLY')),
    weekday INTEGER,
    month_day INTEGER,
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
    CHECK ((frequency = 'MONTHLY' AND month_day IS NOT NULL AND month_day BETWEEN 1 AND 31)
        OR (frequency <> 'MONTHLY' AND month_day IS NULL)),
    CHECK ((state = 'ACTIVE' AND next_run_ms IS NOT NULL) OR (state <> 'ACTIVE' AND next_run_ms IS NULL))
);

INSERT INTO ordinary_task_schedule_monthly (
    id, actor, owner_authority, name, prompt, skill_ref, frequency, weekday, local_time, time_zone,
    state, next_run_ms, last_run_ms, last_task_id, blocked_reason, created_ms
)
SELECT id, actor, owner_authority, name, prompt, skill_ref, frequency, weekday, local_time, time_zone,
    state, next_run_ms, last_run_ms, last_task_id, blocked_reason, created_ms
FROM ordinary_task_schedule;

DROP TABLE ordinary_task_schedule;
ALTER TABLE ordinary_task_schedule_monthly RENAME TO ordinary_task_schedule;

CREATE INDEX ordinary_task_schedule_due ON ordinary_task_schedule (state, next_run_ms, id);
CREATE INDEX ordinary_task_schedule_owner ON ordinary_task_schedule (actor, created_ms, id);
