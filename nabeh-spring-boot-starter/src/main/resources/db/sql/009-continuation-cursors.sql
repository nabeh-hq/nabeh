-- nabeh_continuation_cursor table
-- PostgreSQL / H2
CREATE TABLE IF NOT EXISTS nabeh_continuation_cursor (
    cursor_id VARCHAR(64) NOT NULL,
    scope_key CHAR(64) NOT NULL,
    conversation_id VARCHAR(128),
    is_active BOOLEAN NOT NULL,
    root_question TEXT NOT NULL,
    root_sql TEXT NOT NULL,
    base_sql TEXT NOT NULL,
    base_explanation TEXT,
    language VARCHAR(16) NOT NULL,
    default_page_size INT NOT NULL,
    current_offset INT NOT NULL,
    last_returned_count INT NOT NULL,
    total_row_count BIGINT,
    has_more BOOLEAN NOT NULL,
    scalar_aggregate BOOLEAN NOT NULL,
    explicit_row_limit BOOLEAN NOT NULL,
    order_deterministic BOOLEAN NOT NULL,
    consecutive_pages INT NOT NULL,
    created_at_ms BIGINT NOT NULL,
    expires_at_ms BIGINT NOT NULL,
    PRIMARY KEY (scope_key, cursor_id)
);
CREATE INDEX IF NOT EXISTS nabeh_cont_cursor_active
    ON nabeh_continuation_cursor (scope_key, conversation_id, is_active);
CREATE INDEX IF NOT EXISTS nabeh_cont_cursor_exp
    ON nabeh_continuation_cursor (expires_at_ms);
