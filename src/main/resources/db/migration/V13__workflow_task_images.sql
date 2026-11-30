CREATE TABLE workflow_task_images (
    task_id VARCHAR(128) PRIMARY KEY REFERENCES work_task(id) ON DELETE CASCADE,
    images_json TEXT NOT NULL
);
