-- nabeh_ask_audit table
-- PostgreSQL / H2
CREATE TABLE IF NOT EXISTS nabeh_ask_audit (
    audit_id VARCHAR(64) NOT NULL PRIMARY KEY,
    session_id VARCHAR(128),
    tenant_id VARCHAR(256),
    actor_id VARCHAR(512) NOT NULL,
    question TEXT NOT NULL,
    sql_text TEXT,
    explanation TEXT,
    answer TEXT,
    language VARCHAR(16),
    outcome VARCHAR(16) NOT NULL,
    cancelled BOOLEAN NOT NULL,
    error_type VARCHAR(128),
    error_message VARCHAR(2000),
    row_count INT,
    cached BOOLEAN NOT NULL,
    use_cache BOOLEAN NOT NULL,
    answer_requested VARCHAR(8) NOT NULL,
    origin VARCHAR(16) NOT NULL,
    warnings_json TEXT,
    stage_timings_json TEXT,
    timezone VARCHAR(64),
    created_at TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS nabeh_ask_audit_session ON nabeh_ask_audit (tenant_id, actor_id, session_id, created_at);
CREATE INDEX IF NOT EXISTS nabeh_ask_audit_created ON nabeh_ask_audit (created_at);
