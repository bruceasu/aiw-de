CREATE TABLE execution_workbench_images (
    owner_id VARCHAR(64) NOT NULL,
    task_id VARCHAR(128) NOT NULL,
    ref_id VARCHAR(96) NOT NULL,
    images TEXT NOT NULL,
    PRIMARY KEY(owner_id,task_id,ref_id)
);
