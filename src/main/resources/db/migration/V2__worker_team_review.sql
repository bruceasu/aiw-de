-- Human assessments are revisions of one finished attempt. Retain the original report on the attempt.
CREATE TABLE worker_team_review (
    attempt_id VARCHAR(128) NOT NULL REFERENCES execution_attempt(id) ON DELETE CASCADE,
    revision INTEGER NOT NULL CHECK (revision > 0),
    member_id VARCHAR(80) NOT NULL REFERENCES worker_team_member(id),
    actor VARCHAR(128) NOT NULL,
    evidence_digest VARCHAR(64) NOT NULL,
    human_verdict VARCHAR(24) NOT NULL CHECK (human_verdict IN ('PASS','REPAIR_REQUIRED','FAILED')),
    rationale TEXT NOT NULL,
    lesson TEXT NOT NULL,
    created_ms BIGINT NOT NULL,
    PRIMARY KEY (attempt_id, revision)
);

CREATE INDEX worker_team_review_member ON worker_team_review(member_id, actor, created_ms DESC);
