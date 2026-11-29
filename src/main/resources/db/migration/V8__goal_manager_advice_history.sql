CREATE TABLE goal_manager_advice (
    id VARCHAR(160) PRIMARY KEY,
    goal_id VARCHAR(64) NOT NULL REFERENCES goal_draft(id),
    source_revision BIGINT NOT NULL,
    kind VARCHAR(32) NOT NULL,
    advice TEXT NOT NULL,
    created_ms BIGINT NOT NULL
);
CREATE INDEX goal_manager_advice_goal ON goal_manager_advice(goal_id, created_ms, id);

-- Historical manager posts use manager-<revision>, with an optional 16-digit hash suffix.
INSERT INTO goal_manager_advice(id,goal_id,source_revision,kind,advice,created_ms)
 SELECT 'legacy-' || t.id || '-' || p.id, g.id,
        CAST(SUBSTR(p.id,9,LENGTH(p.id)-8-CASE WHEN SUBSTR(p.id,9) LIKE '%-%' THEN 17 ELSE 0 END) AS BIGINT),
        'NEEDS_CLARIFICATION',p.body,p.created_ms
 FROM discussion_post p JOIN discussion_thread t ON t.id=p.thread_id
 JOIN goal_draft g ON g.id=t.wish_id AND g.actor=t.actor
 WHERE p.author_role='MANAGER' AND p.id LIKE 'manager-%';
