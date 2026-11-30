ALTER TABLE discussion_post ADD COLUMN images_json TEXT NOT NULL DEFAULT '[]';
ALTER TABLE discussion_post ADD COLUMN image_count INTEGER NOT NULL DEFAULT 0;

CREATE TABLE workflow_question_decision_image (
    decision_id VARCHAR(128) PRIMARY KEY REFERENCES workflow_question_decision(id) ON DELETE CASCADE,
    images_json TEXT NOT NULL
);

CREATE TABLE question_task_image (
    task_id VARCHAR(128) PRIMARY KEY,
    images_json TEXT NOT NULL
);
