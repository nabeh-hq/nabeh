package io.github.nabehhq.nabeh.savedquery.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.support.CronExpression;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ScheduleKind;
import io.github.nabehhq.nabeh.notification.repository.JdbcNotificationDeliveryRepository;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRepository;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleCompiler;

/** JDBC schedules. Old {@code nabeh_schedule_runs} rows are dropped, not imported. */
public class JdbcScheduleRepository implements ScheduleRepository {

    static final String TABLE = "nabeh_schedules";
    static final String RUNS = "nabeh_schedule_runs";

    private final JdbcTemplate jdbc;
    private final @Nullable ObjectProvider<NotificationDeliveryRepository> deliveries;
    private final NotificationDeliveryRepository fallbackDeliveries;

    public JdbcScheduleRepository(DataSource dataSource) {
        this(dataSource, null);
    }

    public JdbcScheduleRepository(DataSource dataSource,
            @Nullable ObjectProvider<NotificationDeliveryRepository> deliveries) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.deliveries = deliveries;
        this.fallbackDeliveries = new JdbcNotificationDeliveryRepository(dataSource);
    }

    @Override
    public void insert(ScheduleRows.StoredSchedule schedule) {
        jdbc.update("""
                INSERT INTO nabeh_schedules (schedule_id, saved_query_id, tenant_id, actor_id, name, format,
                    kind, cron, run_at, definition_key, timezone, enabled, next_fire_at, consecutive_failures,
                    paused_reason, last_run_at, last_report_id, last_outcome, created_at, updated_at,
                    notify_email_enabled, notify_events, notify_email_address, notify_locale)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                schedule.scheduleId(), schedule.savedQueryId(), tenant(schedule.tenantId()), schedule.actorId(),
                schedule.name(), schedule.format().id(), schedule.kind().name(), schedule.cron(), ts(schedule.runAt()),
                schedule.definitionKey(), schedule.timezone(), schedule.enabled(), ts(schedule.nextFireAt()),
                schedule.consecutiveFailures(), schedule.pausedReason(), ts(schedule.lastRunAt()),
                schedule.lastReportId(), schedule.lastOutcome(), ts(schedule.createdAt()), ts(schedule.updatedAt()),
                schedule.notifyEmailEnabled(), schedule.notifyEvents(), schedule.notifyEmailAddress(),
                schedule.notifyLocale());
    }

    @Override
    public Optional<ScheduleRows.StoredSchedule> findById(String scheduleId) {
        try {
            return Optional.ofNullable(jdbc.queryForObject("SELECT * FROM nabeh_schedules WHERE schedule_id = ?",
                    (rs, n) -> map(rs), scheduleId));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    @Override
    public List<ScheduleRows.StoredSchedule> list(@Nullable String tenantId, @Nullable String savedQueryId) {
        if (savedQueryId != null && !savedQueryId.isBlank()) {
            return jdbc.query("""
                    SELECT * FROM nabeh_schedules WHERE tenant_id = ? AND saved_query_id = ?
                    ORDER BY created_at DESC, schedule_id DESC""", (rs, n) -> map(rs), tenant(tenantId), savedQueryId);
        }
        return jdbc.query("""
                SELECT * FROM nabeh_schedules WHERE tenant_id = ?
                ORDER BY created_at DESC, schedule_id DESC""", (rs, n) -> map(rs), tenant(tenantId));
    }

    @Override
    public int countBySavedQuery(String savedQueryId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM nabeh_schedules WHERE saved_query_id = ?",
                Integer.class, savedQueryId);
        return count == null ? 0 : count;
    }

    @Override
    public boolean nameTaken(String savedQueryId, String name, @Nullable String exceptScheduleId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM nabeh_schedules
                 WHERE saved_query_id = ? AND name = ? AND schedule_id <> ?""", Integer.class, savedQueryId, name,
                exceptScheduleId == null ? "" : exceptScheduleId);
        return count != null && count > 0;
    }

    @Override
    public boolean definitionTaken(String savedQueryId, String definitionKey, @Nullable String exceptScheduleId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM nabeh_schedules
                 WHERE saved_query_id = ? AND definition_key = ? AND schedule_id <> ?""", Integer.class, savedQueryId,
                definitionKey, exceptScheduleId == null ? "" : exceptScheduleId);
        return count != null && count > 0;
    }

    @Override
    public void replace(ScheduleRows.StoredSchedule schedule) {
        jdbc.update("""
                UPDATE nabeh_schedules SET name = ?, format = ?, kind = ?, cron = ?, run_at = ?,
                    definition_key = ?, timezone = ?, enabled = ?, next_fire_at = ?,
                    consecutive_failures = ?, paused_reason = ?, updated_at = ?,
                    notify_email_enabled = ?, notify_events = ?, notify_email_address = ?, notify_locale = ?
                 WHERE schedule_id = ?""", schedule.name(), schedule.format().id(), schedule.kind().name(),
                schedule.cron(), ts(schedule.runAt()), schedule.definitionKey(), schedule.timezone(),
                schedule.enabled(), ts(schedule.nextFireAt()), schedule.consecutiveFailures(), schedule.pausedReason(),
                ts(schedule.updatedAt()), schedule.notifyEmailEnabled(), schedule.notifyEvents(),
                schedule.notifyEmailAddress(), schedule.notifyLocale(), schedule.scheduleId());
    }

    @Override
    public void delete(String scheduleId) {
        deliveryRepository().cancelPendingBySchedule(scheduleId);
        jdbc.update("DELETE FROM nabeh_schedule_runs WHERE schedule_id = ?", scheduleId);
        jdbc.update("DELETE FROM nabeh_schedules WHERE schedule_id = ?", scheduleId);
    }

    @Override
    public void deleteBySavedQuery(String savedQueryId) {
        List<String> scheduleIds = jdbc.query("SELECT schedule_id FROM nabeh_schedules WHERE saved_query_id = ?",
                (rs, n) -> rs.getString(1), savedQueryId);
        deliveryRepository().cancelPendingBySchedules(scheduleIds);
        jdbc.update("DELETE FROM nabeh_schedule_runs WHERE saved_query_id = ?", savedQueryId);
        jdbc.update("DELETE FROM nabeh_schedules WHERE saved_query_id = ?", savedQueryId);
    }

    private NotificationDeliveryRepository deliveryRepository() {
        NotificationDeliveryRepository provided = deliveries == null ? null : deliveries.getIfAvailable();
        return provided != null ? provided : fallbackDeliveries;
    }

    @Override
    public ScheduleRows.ScheduleClaim claimDue(Instant now, int limit) {
        int effective = Math.max(1, Math.min(limit, 100));
        List<ScheduleRows.StoredSchedule> due = jdbc.query("""
                SELECT * FROM nabeh_schedules
                 WHERE enabled = TRUE AND next_fire_at <= ?
                 ORDER BY next_fire_at, schedule_id
                 LIMIT ?""", (rs, n) -> map(rs), ts(now), effective);
        List<ScheduleRows.DueSchedule> claimed = new ArrayList<>();
        int lost = 0;
        List<ScheduleRows.PausedSchedule> pausedSchedules = new ArrayList<>();
        for (ScheduleRows.StoredSchedule row : due) {
            Instant expected = row.nextFireAt();
            if (expected == null) {
                lost++;
                continue;
            }
            if (row.kind() == ScheduleKind.ONCE) {
                int updated = jdbc.update("""
                        UPDATE nabeh_schedules SET enabled = FALSE, next_fire_at = NULL
                         WHERE schedule_id = ? AND enabled = TRUE AND next_fire_at = ?""", row.scheduleId(),
                        ts(expected));
                if (updated == 1) {
                    claimed.add(dueOf(row, expected));
                } else {
                    lost++;
                }
                continue;
            }
            CronExpression expression = ScheduleCompiler.tryParse(row.cron());
            ZoneId zone = zoneOrNull(row.timezone());
            ZonedDateTime next = expression == null || zone == null ? null : expression.next(now.atZone(zone));
            if (expression == null || zone == null || next == null) {
                int updated = jdbc.update("""
                        UPDATE nabeh_schedules
                           SET enabled = FALSE, paused_reason = 'INVALID_CRON', next_fire_at = NULL
                         WHERE schedule_id = ? AND enabled = TRUE AND next_fire_at = ?""", row.scheduleId(),
                        ts(expected));
                if (updated == 1) {
                    String runId = "sr-" + UUID.randomUUID();
                    insertRun(new ScheduleRows.ScheduleRunRow(runId, row.scheduleId(), row.savedQueryId(),
                            row.tenantId(), row.actorId(), expected, now, "INVALID_CRON", null, "INVALID_CRON",
                            "The stored cron expression is no longer valid"));
                    pausedSchedules.add(
                            new ScheduleRows.PausedSchedule(row.scheduleId(), runId, row.savedQueryId(), row.tenantId(),
                                    row.actorId(), row.name(), row.timezone(), "INVALID_CRON", row.notifyEmailEnabled(),
                                    row.notifyEvents(), row.notifyEmailAddress(), row.notifyLocale()));
                } else {
                    lost++;
                }
                continue;
            }
            int updated = jdbc.update("""
                    UPDATE nabeh_schedules SET next_fire_at = ?
                     WHERE schedule_id = ? AND enabled = TRUE AND next_fire_at = ?""", ts(next.toInstant()),
                    row.scheduleId(), ts(expected));
            if (updated == 1) {
                claimed.add(dueOf(row, expected));
            } else {
                lost++;
            }
        }
        return new ScheduleRows.ScheduleClaim(List.copyOf(claimed), lost, List.copyOf(pausedSchedules));
    }

    @Override
    public void restoreOnce(String scheduleId, Instant nextFireAt) {
        jdbc.update("""
                UPDATE nabeh_schedules SET enabled = TRUE, next_fire_at = ?
                 WHERE schedule_id = ?""", ts(nextFireAt), scheduleId);
    }

    @Override
    public void recordFailure(String scheduleId, int failures, boolean pause) {
        if (pause) {
            jdbc.update("""
                    UPDATE nabeh_schedules
                       SET consecutive_failures = ?, enabled = FALSE,
                           paused_reason = 'CONSECUTIVE_FAILURES', next_fire_at = NULL
                     WHERE schedule_id = ?""", failures, scheduleId);
        } else {
            jdbc.update("UPDATE nabeh_schedules SET consecutive_failures = ? WHERE schedule_id = ?", failures,
                    scheduleId);
        }
    }

    @Override
    public void clearFailures(String scheduleId) {
        jdbc.update("UPDATE nabeh_schedules SET consecutive_failures = 0 WHERE schedule_id = ?", scheduleId);
    }

    @Override
    public void noteRun(String scheduleId, Instant at, String outcome, @Nullable String reportId) {
        if (reportId != null) {
            jdbc.update("""
                    UPDATE nabeh_schedules SET last_run_at = ?, last_outcome = ?, last_report_id = ?
                     WHERE schedule_id = ?""", ts(at), outcome, reportId, scheduleId);
        } else {
            jdbc.update("""
                    UPDATE nabeh_schedules SET last_run_at = ?, last_outcome = ? WHERE schedule_id = ?""", ts(at),
                    outcome, scheduleId);
        }
    }

    @Override
    public void insertRun(ScheduleRows.ScheduleRunRow row) {
        try {
            jdbc.update("""
                    INSERT INTO nabeh_schedule_runs (run_id, schedule_id, saved_query_id, tenant_id, actor_id,
                        scheduled_for, fired_at, outcome, report_id, error_code, error_message)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", row.runId(), row.scheduleId(), row.savedQueryId(),
                    tenant(row.tenantId()), row.actorId(), ts(row.scheduledFor()), ts(row.firedAt()), row.outcome(),
                    row.reportId(), row.errorCode(), row.errorMessage());
        } catch (DataIntegrityViolationException e) {
            throw e;
        }
    }

    @Override
    public List<ScheduleRows.ScheduleRunRow> listRuns(String scheduleId, int offset, int limit) {
        int effective = Math.max(1, Math.min(limit, 200));
        int from = Math.max(offset, 0);
        return jdbc.query("""
                SELECT * FROM nabeh_schedule_runs WHERE schedule_id = ?
                 ORDER BY scheduled_for DESC, run_id DESC LIMIT ? OFFSET ?""", (rs, n) -> mapRun(rs), scheduleId,
                effective, from);
    }

    @Override
    public int countRuns(String scheduleId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM nabeh_schedule_runs WHERE schedule_id = ?",
                Integer.class, scheduleId);
        return count == null ? 0 : count;
    }

    @Override
    public Optional<ScheduleRows.ScheduleRunRow> findRunByReportId(String reportId) {
        List<ScheduleRows.ScheduleRunRow> rows = jdbc.query("SELECT * FROM nabeh_schedule_runs WHERE report_id = ?",
                (rs, n) -> mapRun(rs), reportId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void trimRuns(String scheduleId, int keep) {
        List<String> ids = jdbc.query("""
                SELECT run_id FROM nabeh_schedule_runs WHERE schedule_id = ?
                 ORDER BY scheduled_for ASC, run_id ASC""", (rs, n) -> rs.getString(1), scheduleId);
        int drop = ids.size() - Math.max(keep, 0);
        for (int i = 0; i < drop; i++) {
            jdbc.update("DELETE FROM nabeh_schedule_runs WHERE run_id = ?", ids.get(i));
        }
    }

    @Override
    public @Nullable String savedQueryName(String savedQueryId) {
        try {
            return jdbc.queryForObject("SELECT name FROM nabeh_saved_queries WHERE saved_query_id = ?", String.class,
                    savedQueryId);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    private static ScheduleRows.DueSchedule dueOf(ScheduleRows.StoredSchedule row, Instant expected) {
        return new ScheduleRows.DueSchedule(row.scheduleId(), row.savedQueryId(), row.tenantId(), row.actorId(),
                row.kind(), row.format(), row.timezone(), expected, row.consecutiveFailures());
    }

    private static ScheduleRows.StoredSchedule map(ResultSet rs) throws SQLException {
        return new ScheduleRows.StoredSchedule(rs.getString("schedule_id"), rs.getString("saved_query_id"),
                rs.getString("tenant_id"), rs.getString("actor_id"), rs.getString("name"),
                ReportFormat.fromId(rs.getString("format")), ScheduleKind.fromId(rs.getString("kind")),
                nullable(rs, "cron"), instant(rs, "run_at"), rs.getString("definition_key"), rs.getString("timezone"),
                rs.getBoolean("enabled"), instant(rs, "next_fire_at"), rs.getInt("consecutive_failures"),
                nullable(rs, "paused_reason"), instant(rs, "last_run_at"), nullable(rs, "last_report_id"),
                nullable(rs, "last_outcome"), instantRequired(rs, "created_at"), instantRequired(rs, "updated_at"),
                rs.getBoolean("notify_email_enabled"), rs.getString("notify_events"),
                nullable(rs, "notify_email_address"), nullable(rs, "notify_locale"));
    }

    private static ScheduleRows.ScheduleRunRow mapRun(ResultSet rs) throws SQLException {
        return new ScheduleRows.ScheduleRunRow(rs.getString("run_id"), rs.getString("schedule_id"),
                rs.getString("saved_query_id"), rs.getString("tenant_id"), rs.getString("actor_id"),
                instantRequired(rs, "scheduled_for"), instantRequired(rs, "fired_at"), rs.getString("outcome"),
                nullable(rs, "report_id"), nullable(rs, "error_code"), nullable(rs, "error_message"));
    }

    private static @Nullable ZoneId zoneOrNull(@Nullable String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return null;
        }
        try {
            return ScheduleCompiler.zone(timezone);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String tenant(@Nullable String tenantId) {
        return tenantId == null ? "" : tenantId;
    }

    private static Timestamp ts(@Nullable Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static @Nullable String nullable(ResultSet rs, String column) throws SQLException {
        String value = rs.getString(column);
        return rs.wasNull() ? null : value;
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private static Instant instantRequired(ResultSet rs, String column) throws SQLException {
        Instant instant = instant(rs, column);
        if (instant == null) {
            throw new SQLException("Missing timestamp " + column);
        }
        return instant;
    }
}
