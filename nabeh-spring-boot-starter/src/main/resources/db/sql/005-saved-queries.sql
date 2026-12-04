-- nabeh_saved_queries table
-- PostgreSQL / H2
CREATE TABLE IF NOT EXISTS nabeh_saved_queries (
    saved_query_id VARCHAR(64) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    actor_id VARCHAR(255) NOT NULL,
    name VARCHAR(120) NOT NULL,
    sql_text TEXT NOT NULL,
    sql_hash CHAR(64) NOT NULL,
    format VARCHAR(16) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    last_used_at TIMESTAMP NOT NULL,
    last_run_at TIMESTAMP NULL,
    last_report_id VARCHAR(64) NULL,
    last_run_by VARCHAR(255) NULL,
    last_run_status VARCHAR(16) NULL,
    last_error_code VARCHAR(32) NULL,
    last_error_message TEXT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_saved_queries_hash ON nabeh_saved_queries (tenant_id, actor_id, sql_hash);
CREATE INDEX IF NOT EXISTS idx_nabeh_saved_queries_listing ON nabeh_saved_queries (tenant_id, last_used_at, saved_query_id);
