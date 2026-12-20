CREATE TABLE telegram_account (
 owner_id VARCHAR(128) PRIMARY KEY REFERENCES authority_owner(id),
 bot_id VARCHAR(64) NOT NULL, binding_generation BIGINT,
 code_digest VARCHAR(64) UNIQUE, expires_ms BIGINT NOT NULL
);

CREATE TABLE telegram_task_draft (
 owner_id VARCHAR(128) PRIMARY KEY REFERENCES authority_owner(id),
 binding_generation BIGINT NOT NULL, draft_id VARCHAR(36) NOT NULL,
 update_id BIGINT NOT NULL, instruction TEXT NOT NULL, expires_ms BIGINT NOT NULL
);

CREATE TABLE telegram_task_notice (
 bot_id VARCHAR(64) NOT NULL, attempt_id VARCHAR(128) NOT NULL,
 owner_id VARCHAR(128) NOT NULL REFERENCES authority_owner(id), binding_generation BIGINT NOT NULL,
 task_id VARCHAR(128) NOT NULL, summary TEXT NOT NULL, state VARCHAR(16) NOT NULL,
 PRIMARY KEY (bot_id,attempt_id)
);
