-- Nabeh scheduled report notification locale (matches Liquibase 012-schedule-locale.yaml).
ALTER TABLE nabeh_schedules ADD COLUMN IF NOT EXISTS notify_locale VARCHAR(16) NULL;
