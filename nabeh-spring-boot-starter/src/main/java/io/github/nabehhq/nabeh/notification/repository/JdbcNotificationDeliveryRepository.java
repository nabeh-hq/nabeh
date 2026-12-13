package io.github.nabehhq.nabeh.notification.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.nabehhq.nabeh.notification.NotificationEventType;
import io.github.nabehhq.nabeh.notification.repository.NotificationDeliveryRecord.DeliveryStatus;

/**
 * JDBC implementation of {@link NotificationDeliveryRepository} backed by {@code nabeh_notification_deliveries}.
 */
public class JdbcNotificationDeliveryRepository implements NotificationDeliveryRepository {

    private final JdbcTemplate jdbc;

    public JdbcNotificationDeliveryRepository(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public boolean insertIgnore(NotificationDeliveryRecord record) {
        String tenant = tenant(record.tenantId());
        try {
            jdbc.update("""
                    INSERT INTO nabeh_notification_deliveries (delivery_id, event_key, channel_id, tenant_id,
                        actor_id, recipient, event_type, schedule_id, report_id, payload_json, status,
                        attempts, max_attempts, next_attempt_at, locked_until, sent_at, last_error_code,
                        last_error_message, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", record.deliveryId(),
                    record.eventKey(), record.channelId(), tenant, record.actorId(), record.recipient(),
                    record.eventType().name(), record.scheduleId(), record.reportId(), record.payloadJson(),
                    record.status().name(), record.attempts(), record.maxAttempts(), ts(record.nextAttemptAt()),
                    ts(record.lockedUntil()), ts(record.sentAt()), record.lastErrorCode(), record.lastErrorMessage(),
                    ts(record.createdAt()), ts(record.updatedAt()));
            return true;
        } catch (DataIntegrityViolationException e) {
            Integer existing = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM nabeh_notification_deliveries
                     WHERE tenant_id = ? AND actor_id = ? AND event_key = ? AND channel_id = ?""", Integer.class,
                    tenant, record.actorId(), record.eventKey(), record.channelId());
            if (existing != null && existing > 0) {
                return false;
            }
            throw e;
        }
    }

    @Override
    public Optional<NotificationDeliveryRecord> findById(String deliveryId) {
        try {
            return Optional
                    .ofNullable(jdbc.queryForObject("SELECT * FROM nabeh_notification_deliveries WHERE delivery_id = ?",
                            (rs, n) -> map(rs), deliveryId));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    @Override
    public int countForScheduleSince(@Nullable String tenantId, String scheduleId, NotificationEventType eventType,
            Instant since) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM nabeh_notification_deliveries
                 WHERE tenant_id = ? AND schedule_id = ? AND event_type = ? AND created_at >= ?""", Integer.class,
                tenant(tenantId), scheduleId, eventType.name(), ts(since));
        return count == null ? 0 : count;
    }

    @Override
    public List<NotificationDeliveryRecord> findDueCandidates(Instant now, int limit) {
        int effective = Math.max(1, Math.min(limit, 100));
        Timestamp tsNow = ts(now);
        return jdbc.query("""
                SELECT * FROM nabeh_notification_deliveries
                 WHERE (status = 'PENDING' AND next_attempt_at <= ?)
                    OR (status = 'SENDING' AND locked_until <= ?)
                 ORDER BY next_attempt_at ASC, delivery_id ASC
                 LIMIT ?""", (rs, n) -> map(rs), tsNow, tsNow, effective);
    }

    @Override
    public boolean claimForSending(String deliveryId, Instant now, Instant lockedUntil) {
        Timestamp tsNow = ts(now);
        int updated = jdbc.update("""
                UPDATE nabeh_notification_deliveries
                   SET status = 'SENDING',
                       attempts = attempts + 1,
                       locked_until = ?,
                       updated_at = ?
                 WHERE delivery_id = ?
                   AND attempts < max_attempts
                   AND ((status = 'PENDING' AND next_attempt_at <= ?)
                     OR (status = 'SENDING' AND locked_until <= ?))""", ts(lockedUntil), tsNow, deliveryId, tsNow,
                tsNow);
        return updated == 1;
    }

    @Override
    public boolean markLeaseExhaustedDead(String deliveryId, Instant now) {
        Timestamp tsNow = ts(now);
        int updated = jdbc.update("""
                UPDATE nabeh_notification_deliveries
                   SET status = 'DEAD',
                       locked_until = NULL,
                       last_error_code = 'LEASE_EXHAUSTED',
                       last_error_message = 'Delivery lease expired after maximum attempts',
                       updated_at = ?
                 WHERE delivery_id = ? AND status = 'SENDING' AND locked_until <= ? AND attempts >= max_attempts""",
                tsNow, deliveryId, tsNow);
        return updated == 1;
    }

    @Override
    public boolean markSent(String deliveryId, Instant sentAt) {
        Timestamp tsSent = ts(sentAt);
        int updated = jdbc.update("""
                UPDATE nabeh_notification_deliveries
                   SET status = 'SENT',
                       sent_at = ?,
                       locked_until = NULL,
                       last_error_code = NULL,
                       last_error_message = NULL,
                       updated_at = ?
                 WHERE delivery_id = ? AND status = 'SENDING'""", tsSent, tsSent, deliveryId);
        return updated == 1;
    }

    @Override
    public boolean markRetry(String deliveryId, Instant nextAttemptAt, @Nullable String errorCode,
            @Nullable String errorMessage, Instant updatedAt) {
        int updated = jdbc.update("""
                UPDATE nabeh_notification_deliveries
                   SET status = 'PENDING',
                       next_attempt_at = ?,
                       locked_until = NULL,
                       last_error_code = ?,
                       last_error_message = ?,
                       updated_at = ?
                 WHERE delivery_id = ? AND status = 'SENDING'""", ts(nextAttemptAt), errorCode, errorMessage,
                ts(updatedAt), deliveryId);
        return updated == 1;
    }

    @Override
    public boolean markDead(String deliveryId, @Nullable String errorCode, @Nullable String errorMessage,
            Instant updatedAt) {
        int updated = jdbc.update("""
                UPDATE nabeh_notification_deliveries
                   SET status = 'DEAD',
                       locked_until = NULL,
                       last_error_code = ?,
                       last_error_message = ?,
                       updated_at = ?
                 WHERE delivery_id = ? AND status = 'SENDING'""", errorCode, errorMessage, ts(updatedAt), deliveryId);
        return updated == 1;
    }

    @Override
    public int cancelPendingBySchedule(String scheduleId) {
        return jdbc.update("DELETE FROM nabeh_notification_deliveries WHERE schedule_id = ? AND status = 'PENDING'",
                scheduleId);
    }

    @Override
    public int cancelPendingBySchedules(Collection<String> scheduleIds) {
        if (scheduleIds == null || scheduleIds.isEmpty()) {
            return 0;
        }
        List<String> list = new ArrayList<>(scheduleIds);
        int deleted = 0;
        for (int start = 0; start < list.size(); start += 200) {
            List<String> chunk = list.subList(start, Math.min(start + 200, list.size()));
            List<String> placeholders = new ArrayList<>(chunk.size());
            for (int i = 0; i < chunk.size(); i++) {
                placeholders.add("?");
            }
            String sql = "DELETE FROM nabeh_notification_deliveries WHERE status = 'PENDING' AND schedule_id IN ("
                    + String.join(",", placeholders) + ")";
            deleted += jdbc.update(sql, chunk.toArray());
        }
        return deleted;
    }

    @Override
    public int deleteCompletedBefore(Instant cutoff) {
        return jdbc.update("""
                DELETE FROM nabeh_notification_deliveries
                 WHERE status IN ('SENT', 'DEAD') AND updated_at < ?""", ts(cutoff));
    }

    @Override
    public long countDead() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM nabeh_notification_deliveries WHERE status = 'DEAD'",
                Long.class);
        return count == null ? 0L : count;
    }

    private static NotificationDeliveryRecord map(ResultSet rs) throws SQLException {
        return new NotificationDeliveryRecord(rs.getString("delivery_id"), rs.getString("event_key"),
                rs.getString("channel_id"), rs.getString("tenant_id"), rs.getString("actor_id"),
                rs.getString("recipient"), NotificationEventType.fromName(rs.getString("event_type")),
                nullable(rs, "schedule_id"), nullable(rs, "report_id"), rs.getString("payload_json"),
                DeliveryStatus.valueOf(rs.getString("status")), rs.getInt("attempts"), rs.getInt("max_attempts"),
                instantRequired(rs, "next_attempt_at"), instant(rs, "locked_until"), instant(rs, "sent_at"),
                nullable(rs, "last_error_code"), nullable(rs, "last_error_message"), instantRequired(rs, "created_at"),
                instantRequired(rs, "updated_at"));
    }

    private static String tenant(@Nullable String tenantId) {
        return tenantId == null ? "" : tenantId;
    }

    private static @Nullable Timestamp ts(@Nullable Instant instant) {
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
