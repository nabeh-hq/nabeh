-- nabeh_reports table
-- PostgreSQL / H2
CREATE TABLE IF NOT EXISTS nabeh_reports (
    report_id VARCHAR(64) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    actor_id VARCHAR(255) NOT NULL,
    idempotency_key VARCHAR(128),
    question TEXT NOT NULL,
    sql_text TEXT,
    format VARCHAR(16) NOT NULL,
    storage_key VARCHAR(512) NOT NULL DEFAULT '',
    status VARCHAR(16) NOT NULL,
    progress_stage VARCHAR(24) NOT NULL,
    row_count BIGINT NOT NULL DEFAULT 0,
    byte_size BIGINT NOT NULL DEFAULT 0,
    estimated_scan_rows BIGINT NOT NULL DEFAULT 0,
    request_timezone VARCHAR(64) NOT NULL DEFAULT 'UTC',
    conversation_id VARCHAR(255),
    saved_query_id VARCHAR(64),
    origin VARCHAR(16),
    error_code VARCHAR(32),
    error_message TEXT,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    worker_id VARCHAR(64),
    heartbeat_at TIMESTAMP,
    attempts INT NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_nabeh_reports_owner ON nabeh_reports (tenant_id, actor_id, created_at);
CREATE INDEX IF NOT EXISTS idx_nabeh_reports_status ON nabeh_reports (status, updated_at);
CREATE INDEX IF NOT EXISTS idx_nabeh_reports_expiry ON nabeh_reports (expires_at);
CREATE INDEX IF NOT EXISTS idx_nabeh_reports_schedule_active ON nabeh_reports (tenant_id, actor_id, saved_query_id, origin, status);
CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_reports_idem ON nabeh_reports (tenant_id, actor_id, idempotency_key);
