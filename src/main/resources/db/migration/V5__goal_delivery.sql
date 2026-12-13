-- Business actions stay with the agreement the owner saw, even after a later amendment.
CREATE TABLE goal_delivery (
    goal_id VARCHAR(64) NOT NULL,
    entry_no INTEGER NOT NULL CHECK (entry_no > 0),
    business_revision BIGINT NOT NULL,
    entry_json TEXT NOT NULL,
    PRIMARY KEY (goal_id, entry_no),
    FOREIGN KEY (goal_id, business_revision) REFERENCES goal_business_revision(goal_id, revision)
);
