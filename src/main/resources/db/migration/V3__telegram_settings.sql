CREATE TABLE telegram_bot_settings (
 id INTEGER PRIMARY KEY CHECK (id=1), enabled BOOLEAN NOT NULL,
 token_cipher TEXT
);

CREATE TABLE telegram_pairing (
 owner_id VARCHAR(128) PRIMARY KEY REFERENCES authority_owner(id),
 bot_id VARCHAR(64) NOT NULL, session_digest VARCHAR(64) NOT NULL,
 nonce_digest VARCHAR(64) NOT NULL UNIQUE, chat_id VARCHAR(32),
 otp_digest VARCHAR(64), attempts INTEGER NOT NULL DEFAULT 0, expires_ms BIGINT NOT NULL
);
