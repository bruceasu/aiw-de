ALTER TABLE goal_manager_turn ADD COLUMN image_ids TEXT NOT NULL DEFAULT '[]';
ALTER TABLE goal_manager_turn ADD COLUMN image_request_digest VARCHAR(64);
ALTER TABLE goal_manager_advice ADD COLUMN image_ids TEXT NOT NULL DEFAULT '[]';
