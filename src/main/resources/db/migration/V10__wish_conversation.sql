CREATE TABLE goal_manager_turn (
    goal_id VARCHAR(64) NOT NULL REFERENCES goal_draft(id),
    source_revision BIGINT NOT NULL,
    advice_id VARCHAR(160) NOT NULL REFERENCES goal_manager_advice(id),
    message TEXT NOT NULL,
    agreed_goal TEXT,
    project_id VARCHAR(64),
    execution_id VARCHAR(80),
    PRIMARY KEY (goal_id, source_revision)
);

ALTER TABLE selected_goal_proposal ADD COLUMN goal_id VARCHAR(64) REFERENCES goal_draft(id);
UPDATE selected_goal_proposal SET goal_id=(
    SELECT g.id FROM goal_draft g JOIN authority_owner o ON o.actor=g.actor
     WHERE o.id=selected_goal_proposal.owner_id
       AND selected_goal_proposal.receipt_json LIKE '%"goalId":"' || g.id || '"%'
);
CREATE INDEX selected_goal_proposal_goal ON selected_goal_proposal(goal_id);
