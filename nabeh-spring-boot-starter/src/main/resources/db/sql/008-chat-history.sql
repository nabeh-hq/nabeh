-- nabeh_chat, nabeh_chat_message, nabeh_chat_tombstone tables
-- PostgreSQL / H2
CREATE TABLE IF NOT EXISTS nabeh_chat (
    conversation_id VARCHAR(128) NOT NULL,
    tenant_id VARCHAR(256) NOT NULL DEFAULT '',
    actor_id VARCHAR(512) NOT NULL,
    title VARCHAR(80) NOT NULL,
    pinned BOOLEAN NOT NULL,
    title_user_set BOOLEAN NOT NULL,
    context_cleared_at TIMESTAMP,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    PRIMARY KEY (tenant_id, conversation_id, actor_id)
);
CREATE INDEX IF NOT EXISTS nabeh_chat_recent ON nabeh_chat (tenant_id, actor_id, pinned, updated_at);

CREATE TABLE IF NOT EXISTS nabeh_chat_message (
    message_id VARCHAR(64) NOT NULL PRIMARY KEY,
    conversation_id VARCHAR(128) NOT NULL,
    tenant_id VARCHAR(256) NOT NULL DEFAULT '',
    actor_id VARCHAR(512) NOT NULL,
    question TEXT NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    sql_text TEXT,
    explanation TEXT,
    answer TEXT,
    error_code VARCHAR(64),
    error_message VARCHAR(2000),
    row_count INT,
    preview_truncated BOOLEAN NOT NULL,
    preview_json TEXT,
    created_at TIMESTAMP NOT NULL,
    is_continuation BOOLEAN NOT NULL DEFAULT FALSE,
    pagination_json TEXT,
    cursor_id VARCHAR(64),
    pagination_version INT NOT NULL DEFAULT 0,
    CONSTRAINT nabeh_chat_message_chat
        FOREIGN KEY (tenant_id, conversation_id, actor_id)
        REFERENCES nabeh_chat (tenant_id, conversation_id, actor_id)
        ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS nabeh_chat_message_thread
    ON nabeh_chat_message (tenant_id, actor_id, conversation_id, created_at, message_id);
CREATE INDEX IF NOT EXISTS nabeh_chat_message_cursor
    ON nabeh_chat_message (tenant_id, actor_id, conversation_id, cursor_id);

CREATE TABLE IF NOT EXISTS nabeh_chat_tombstone (
    conversation_id VARCHAR(128) NOT NULL,
    tenant_id VARCHAR(256) NOT NULL DEFAULT '',
    actor_id VARCHAR(512) NOT NULL,
    deleted_at TIMESTAMP NOT NULL,
    PRIMARY KEY (tenant_id, conversation_id, actor_id)
);
