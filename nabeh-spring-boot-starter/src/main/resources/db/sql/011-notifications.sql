-- Scheduled report notifications: schedule columns, in-app inbox, and email outbox
-- PostgreSQL / H2
ALTER TABLE nabeh_schedules ADD COLUMN IF NOT EXISTS notify_email_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE nabeh_schedules ADD COLUMN IF NOT EXISTS notify_events VARCHAR(128) NOT NULL DEFAULT 'READY,FAILED,PAUSED';
ALTER TABLE nabeh_schedules ADD COLUMN IF NOT EXISTS notify_email_address VARCHAR(320) NULL;

CREATE TABLE IF NOT EXISTS nabeh_notifications (
    notification_id  VARCHAR(64)   PRIMARY KEY,
    event_key        VARCHAR(160)  NOT NULL,
    tenant_id        VARCHAR(64)   NOT NULL DEFAULT '',
    actor_id         VARCHAR(128)  NOT NULL,
    event_type       VARCHAR(32)   NOT NULL,
    schedule_id      VARCHAR(64)   NULL,
    saved_query_id   VARCHAR(64)   NULL,
    report_id        VARCHAR(64)   NULL,
    title            VARCHAR(200)  NOT NULL,
    message          VARCHAR(1000) NOT NULL,
    read_at          TIMESTAMP     NULL,
    created_at       TIMESTAMP     NOT NULL,
    expires_at       TIMESTAMP     NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_notifications_event
    ON nabeh_notifications (tenant_id, actor_id, event_key);
CREATE INDEX IF NOT EXISTS idx_nabeh_notifications_inbox
    ON nabeh_notifications (tenant_id, actor_id, created_at, notification_id);
CREATE INDEX IF NOT EXISTS idx_nabeh_notifications_unread
    ON nabeh_notifications (tenant_id, actor_id, read_at);
CREATE INDEX IF NOT EXISTS idx_nabeh_notifications_expiry
    ON nabeh_notifications (expires_at);

CREATE TABLE IF NOT EXISTS nabeh_notification_deliveries (
    delivery_id         VARCHAR(64)   PRIMARY KEY,
    event_key           VARCHAR(160)  NOT NULL,
    channel_id          VARCHAR(64)   NOT NULL,
    tenant_id           VARCHAR(64)   NOT NULL DEFAULT '',
    actor_id            VARCHAR(128)  NOT NULL,
    recipient           VARCHAR(512)  NOT NULL,
    event_type          VARCHAR(32)   NOT NULL,
    schedule_id         VARCHAR(64)   NULL,
    report_id           VARCHAR(64)   NULL,
    payload_json        TEXT          NOT NULL,
    status              VARCHAR(16)   NOT NULL,
    attempts            INTEGER       NOT NULL DEFAULT 0,
    max_attempts        INTEGER       NOT NULL DEFAULT 5,
    next_attempt_at     TIMESTAMP     NOT NULL,
    locked_until        TIMESTAMP     NULL,
    sent_at             TIMESTAMP     NULL,
    last_error_code     VARCHAR(64)   NULL,
    last_error_message  VARCHAR(1000) NULL,
    created_at          TIMESTAMP     NOT NULL,
    updated_at          TIMESTAMP     NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_notif_deliv_idemp
    ON nabeh_notification_deliveries (tenant_id, actor_id, event_key, channel_id);
CREATE INDEX IF NOT EXISTS idx_nabeh_notif_deliv_due
    ON nabeh_notification_deliveries (status, next_attempt_at, locked_until);
CREATE INDEX IF NOT EXISTS idx_nabeh_notif_deliv_schedule_cap
    ON nabeh_notification_deliveries (tenant_id, schedule_id, event_type, created_at);
CREATE INDEX IF NOT EXISTS idx_nabeh_notif_deliv_cleanup
    ON nabeh_notification_deliveries (status, updated_at);
