package io.github.nabehhq.nabeh.notification.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.nabehhq.nabeh.notification.NotificationEventType;

/**
 * JDBC implementation of {@link NotificationRepository} backed by {@code nabeh_notifications}.
 */
public class JdbcNotificationRepository implements NotificationRepository {

    private final JdbcTemplate jdbc;

    public JdbcNotificationRepository(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public boolean insertIgnore(NotificationRecord record) {
        String tenant = tenant(record.tenantId());
        try {
            jdbc.update("""
                    INSERT INTO nabeh_notifications (notification_id, event_key, tenant_id, actor_id, event_type,
                        schedule_id, saved_query_id, report_id, title, message, read_at, created_at, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", record.notificationId(), record.eventKey(),
                    tenant, record.actorId(), record.eventType().name(), record.scheduleId(), record.savedQueryId(),
                    record.reportId(), record.title(), record.message(), ts(record.readAt()), ts(record.createdAt()),
                    ts(record.expiresAt()));
            return true;
        } catch (DataIntegrityViolationException e) {
            Integer existing = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM nabeh_notifications
                     WHERE tenant_id = ? AND actor_id = ? AND event_key = ?""", Integer.class, tenant, record.actorId(),
                    record.eventKey());
            if (existing != null && existing > 0) {
                return false;
            }
            throw e;
        }
    }

    @Override
    public List<NotificationRecord> list(@Nullable String tenantId, String actorId, boolean unreadOnly, int offset,
            int limit, Instant now) {
        int effective = Math.max(1, Math.min(limit, 100));
        int from = Math.max(offset, 0);
        String sql = unreadOnly ? """
                SELECT * FROM nabeh_notifications
                 WHERE tenant_id = ? AND actor_id = ? AND expires_at > ? AND read_at IS NULL
                 ORDER BY created_at DESC, notification_id DESC LIMIT ? OFFSET ?""" : """
                SELECT * FROM nabeh_notifications
                 WHERE tenant_id = ? AND actor_id = ? AND expires_at > ?
                 ORDER BY created_at DESC, notification_id DESC LIMIT ? OFFSET ?""";
        return jdbc.query(sql, (rs, n) -> map(rs), tenant(tenantId), actorId, ts(now), effective, from);
    }

    @Override
    public int count(@Nullable String tenantId, String actorId, boolean unreadOnly, Instant now) {
        String sql = unreadOnly ? """
                SELECT COUNT(*) FROM nabeh_notifications
                 WHERE tenant_id = ? AND actor_id = ? AND expires_at > ? AND read_at IS NULL""" : """
                SELECT COUNT(*) FROM nabeh_notifications
                 WHERE tenant_id = ? AND actor_id = ? AND expires_at > ?""";
        Integer count = jdbc.queryForObject(sql, Integer.class, tenant(tenantId), actorId, ts(now));
        return count == null ? 0 : count;
    }

    @Override
    public int countUnread(@Nullable String tenantId, String actorId, Instant now) {
        return count(tenantId, actorId, true, now);
    }

    @Override
    public boolean markRead(@Nullable String tenantId, String actorId, String notificationId, Instant readAt) {
        String tenant = tenant(tenantId);
        int updated = jdbc.update("""
                UPDATE nabeh_notifications SET read_at = ?
                 WHERE notification_id = ? AND tenant_id = ? AND actor_id = ? AND expires_at > ? AND read_at IS NULL""",
                ts(readAt), notificationId, tenant, actorId, ts(readAt));
        if (updated > 0) {
            return true;
        }
        Integer exists = jdbc.queryForObject("""
                SELECT COUNT(*) FROM nabeh_notifications
                 WHERE notification_id = ? AND tenant_id = ? AND actor_id = ? AND expires_at > ?""", Integer.class,
                notificationId, tenant, actorId, ts(readAt));
        return exists != null && exists > 0;
    }

    @Override
    public int markAllRead(@Nullable String tenantId, String actorId, Instant readAt) {
        return jdbc.update("""
                UPDATE nabeh_notifications SET read_at = ?
                 WHERE tenant_id = ? AND actor_id = ? AND expires_at > ? AND read_at IS NULL""", ts(readAt),
                tenant(tenantId), actorId, ts(readAt));
    }

    @Override
    public boolean delete(@Nullable String tenantId, String actorId, String notificationId) {
        return jdbc.update("""
                DELETE FROM nabeh_notifications
                 WHERE notification_id = ? AND tenant_id = ? AND actor_id = ?""", notificationId, tenant(tenantId),
                actorId) > 0;
    }

    @Override
    public int deleteExpired(Instant now) {
        return jdbc.update("DELETE FROM nabeh_notifications WHERE expires_at <= ?", ts(now));
    }

    @Override
    public int trimExcessPerActor(int maxPerActor) {
        if (maxPerActor < 1) {
            return 0;
        }
        record ExcessActor(String tenantId, String actorId, int count) {
        }
        List<ExcessActor> excess = jdbc.query("""
                SELECT tenant_id, actor_id, COUNT(*) AS cnt
                  FROM nabeh_notifications
                 GROUP BY tenant_id, actor_id
                HAVING COUNT(*) > ?""",
                (rs, n) -> new ExcessActor(rs.getString("tenant_id"), rs.getString("actor_id"), rs.getInt("cnt")),
                maxPerActor);
        int totalDeleted = 0;
        for (ExcessActor actor : excess) {
            int drop = actor.count() - maxPerActor;
            if (drop <= 0) {
                continue;
            }
            List<String> ids = jdbc.query("""
                    SELECT notification_id FROM nabeh_notifications
                     WHERE tenant_id = ? AND actor_id = ?
                     ORDER BY created_at ASC, notification_id ASC
                     LIMIT ?""", (rs, n) -> rs.getString(1), actor.tenantId(), actor.actorId(), drop);
            totalDeleted += deleteIds(ids);
        }
        return totalDeleted;
    }

    private int deleteIds(List<String> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        for (int start = 0; start < ids.size(); start += 200) {
            List<String> chunk = ids.subList(start, Math.min(start + 200, ids.size()));
            List<String> placeholders = new ArrayList<>(chunk.size());
            for (int i = 0; i < chunk.size(); i++) {
                placeholders.add("?");
            }
            String sql = "DELETE FROM nabeh_notifications WHERE notification_id IN (" + String.join(",", placeholders)
                    + ")";
            deleted += jdbc.update(sql, chunk.toArray());
        }
        return deleted;
    }

    private static NotificationRecord map(ResultSet rs) throws SQLException {
        return new NotificationRecord(rs.getString("notification_id"), rs.getString("event_key"),
                rs.getString("tenant_id"), rs.getString("actor_id"),
                NotificationEventType.fromName(rs.getString("event_type")), nullable(rs, "schedule_id"),
                nullable(rs, "saved_query_id"), nullable(rs, "report_id"), rs.getString("title"),
                rs.getString("message"), instant(rs, "read_at"), instantRequired(rs, "created_at"),
                instantRequired(rs, "expires_at"));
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
