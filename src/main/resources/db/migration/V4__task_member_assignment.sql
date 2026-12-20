CREATE TABLE task_member_assignment (
    task_id VARCHAR(128) PRIMARY KEY REFERENCES work_task(id) ON DELETE CASCADE,
    member_id VARCHAR(80) NOT NULL REFERENCES worker_team_member(id),
    profile_json TEXT NOT NULL
);

CREATE INDEX idx_task_member_assignment_member ON task_member_assignment(member_id);
