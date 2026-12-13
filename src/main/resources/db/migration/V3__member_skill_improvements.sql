-- References to review revisions stay on the proposal. Never mutate a historical attempt or Skill.
CREATE TABLE worker_team_improvement (
    id VARCHAR(64) PRIMARY KEY,
    actor VARCHAR(128) NOT NULL,
    member_id VARCHAR(80) NOT NULL REFERENCES worker_team_member(id),
    group_key VARCHAR(64) NOT NULL,
    issue_json TEXT NOT NULL,
    state VARCHAR(20) NOT NULL CHECK (state IN ('OPEN','DRAFT','EVALUATING','EVALUATED','FAILED','STALE','APPROVED','DISMISSED')),
    revision BIGINT NOT NULL CHECK (revision > 0),
    draft_json TEXT,
    result_json TEXT,
    decided_by VARCHAR(128),
    decision_note TEXT,
    applied_version INTEGER,
    created_ms BIGINT NOT NULL,
    updated_ms BIGINT NOT NULL
);

CREATE UNIQUE INDEX worker_team_improvement_active ON worker_team_improvement(group_key)
    WHERE state IN ('OPEN','DRAFT','EVALUATING','EVALUATED','FAILED');
CREATE INDEX worker_team_improvement_owner ON worker_team_improvement(actor,updated_ms DESC,id);
