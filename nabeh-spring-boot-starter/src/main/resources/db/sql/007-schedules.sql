-- nabeh_schedules and nabeh_schedule_runs tables
-- PostgreSQL / H2
CREATE TABLE IF NOT EXISTS nabeh_schedules (
    schedule_id VARCHAR(64) PRIMARY KEY,
    saved_query_id VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    actor_id VARCHAR(255) NOT NULL,
    name VARCHAR(120) NOT NULL,
    format VARCHAR(16) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    cron VARCHAR(64),
    run_at TIMESTAMP,
    definition_key VARCHAR(200) NOT NULL,
    timezone VARCHAR(64) NOT NULL,
    enabled BOOLEAN NOT NULL,
    next_fire_at TIMESTAMP,
    consecutive_failures INTEGER NOT NULL DEFAULT 0,
    paused_reason VARCHAR(32),
    last_run_at TIMESTAMP,
    last_report_id VARCHAR(64),
    last_outcome VARCHAR(32),
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_schedules_saved_query FOREIGN KEY (saved_query_id)
        REFERENCES nabeh_saved_queries (saved_query_id) ON DELETE CASCADE,
    CHECK (
        (kind = 'RECURRING' AND cron IS NOT NULL AND run_at IS NULL)
        OR (kind = 'ONCE' AND cron IS NULL AND run_at IS NOT NULL)
    )
);
CREATE INDEX IF NOT EXISTS idx_nabeh_schedules_due ON nabeh_schedules (enabled, next_fire_at);
CREATE INDEX IF NOT EXISTS idx_nabeh_schedules_query ON nabeh_schedules (saved_query_id, created_at, schedule_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_schedules_definition ON nabeh_schedules (saved_query_id, definition_key);
CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_schedules_name ON nabeh_schedules (saved_query_id, name);

CREATE TABLE IF NOT EXISTS nabeh_schedule_runs (
    run_id VARCHAR(64) PRIMARY KEY,
    schedule_id VARCHAR(64) NOT NULL,
    saved_query_id VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
    actor_id VARCHAR(255) NOT NULL,
    scheduled_for TIMESTAMP NOT NULL,
    fired_at TIMESTAMP NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    report_id VARCHAR(64),
    error_code VARCHAR(32),
    error_message TEXT
);
CREATE INDEX IF NOT EXISTS idx_nabeh_schedule_runs_history ON nabeh_schedule_runs (schedule_id, scheduled_for, run_id);
