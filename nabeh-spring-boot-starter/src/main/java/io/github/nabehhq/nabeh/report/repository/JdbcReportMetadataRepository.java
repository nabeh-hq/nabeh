package io.github.nabehhq.nabeh.report.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportMetadata;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;

/**
 * JDBC-backed report metadata repository on the writable persistence DataSource. Supports single-node restart recovery.
 * <p>
 * Schema creation is dialect-aware: MySQL/MariaDB declare indexes inline because they do not support
 * {@code CREATE INDEX IF NOT EXISTS} on all supported versions.
 */
public class JdbcReportMetadataRepository implements ReportMetadataRepository {

    private static final String INSERT = """
            INSERT INTO nabeh_reports (report_id, tenant_id, actor_id, idempotency_key, question, sql_text, format,
                storage_key, status, progress_stage, row_count, byte_size, estimated_scan_rows,
                request_timezone, conversation_id, saved_query_id, origin, error_code, error_message,
                created_at, updated_at, expires_at, worker_id, heartbeat_at, attempts)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";

    private static final String FIND_OWNED = """
            SELECT * FROM nabeh_reports WHERE report_id = ? AND tenant_id = ? AND actor_id = ?""";

    private static final String FIND_BY_ID = """
            SELECT * FROM nabeh_reports WHERE report_id = ?""";

    private static final String FIND_IDEMPOTENCY = """
            SELECT * FROM nabeh_reports WHERE tenant_id = ? AND actor_id = ? AND idempotency_key = ?""";

    private static final String TRANSITION = """
            UPDATE nabeh_reports SET status = ?, updated_at = ?, error_code = ?, error_message = ?
            WHERE report_id = ? AND status = ?""";

    private static final String UPDATE_PROGRESS = """
            UPDATE nabeh_reports SET progress_stage = ?, row_count = ?, byte_size = ?, estimated_scan_rows = ?,
                updated_at = ? WHERE report_id = ? AND status = 'GENERATING'""";

    private static final String LIST_OWNED_FIRST = """
            SELECT * FROM nabeh_reports WHERE tenant_id = ? AND actor_id = ? AND status <> 'DELETED'
            ORDER BY created_at DESC, report_id DESC LIMIT ?""";

    private static final String LIST_OWNED = """
            SELECT * FROM nabeh_reports WHERE tenant_id = ? AND actor_id = ? AND status <> 'DELETED'
            AND (created_at < ? OR (created_at = ? AND report_id < ?))
            ORDER BY created_at DESC, report_id DESC LIMIT ?""";

    private static final String COUNT_ACTIVE = """
            SELECT COUNT(*) FROM nabeh_reports WHERE tenant_id = ? AND actor_id = ?
            AND status IN ('QUEUED', 'GENERATING')""";

    private static final String COUNT_ACTIVE_SCHEDULED = """
            SELECT COUNT(*) FROM nabeh_reports WHERE tenant_id = ? AND actor_id = ?
            AND origin = 'SCHEDULE' AND status IN ('QUEUED', 'GENERATING')
            AND idempotency_key LIKE ?""";

    private static final String FAIL_ORPHANS = """
            UPDATE nabeh_reports SET status = 'FAILED', progress_stage = 'QUEUED', error_code = 'WORKER_RESTARTED',
                error_message = 'Report worker restarted; job was interrupted', updated_at = ?
            WHERE status IN ('QUEUED', 'GENERATING')
            AND (heartbeat_at IS NULL OR heartbeat_at <= ?)""";

    private static final String HEARTBEAT = """
            UPDATE nabeh_reports SET heartbeat_at = ?
            WHERE worker_id = ? AND status IN ('QUEUED', 'GENERATING')""";

    private static final String FIND_QUIET = """
            SELECT * FROM nabeh_reports
            WHERE status IN ('QUEUED', 'GENERATING')
            AND (heartbeat_at IS NULL OR heartbeat_at <= ?)
            ORDER BY heartbeat_at ASC, report_id ASC""";

    private static final String CLAIM_RECOVERY = """
            UPDATE nabeh_reports
            SET worker_id = ?, heartbeat_at = ?, status = 'QUEUED', progress_stage = 'QUEUED',
                row_count = 0, byte_size = 0, attempts = attempts + 1, updated_at = ?,
                error_code = NULL, error_message = NULL
            WHERE report_id = ? AND status IN ('QUEUED', 'GENERATING') AND attempts = ?
            AND (heartbeat_at IS NULL OR heartbeat_at <= ?)""";

    private static final String FAIL_QUIET = """
            UPDATE nabeh_reports SET status = 'FAILED', progress_stage = 'QUEUED', error_code = 'WORKER_RESTARTED',
                error_message = 'Report worker restarted; job was interrupted', updated_at = ?
            WHERE report_id = ? AND status IN ('QUEUED', 'GENERATING') AND attempts = ?
            AND (heartbeat_at IS NULL OR heartbeat_at <= ?)""";

    private static final String ABANDON_RECOVERY = """
            UPDATE nabeh_reports SET heartbeat_at = NULL
            WHERE report_id = ? AND worker_id = ? AND status = 'QUEUED'""";

    private static final String FIND_EXPIRED = """
            SELECT * FROM nabeh_reports WHERE status = 'DELETED' OR expires_at <= ?""";

    private static final String PURGE = "DELETE FROM nabeh_reports WHERE report_id = ?";

    private final JdbcTemplate jdbc;
    private final RowMapper<ReportRecord> mapper = new ReportRowMapper();

    public JdbcReportMetadataRepository(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public void save(ReportRecord record) {
        ReportMetadata m = record.metadata();
        String idempotencyKey = normalizeKey(record.idempotencyKey());
        try {
            jdbc.update(INSERT, m.reportId(), tenantId(m.tenantId()), m.actorId(), idempotencyKey, m.question(),
                    record.sql(), m.format().id(), record.storageKey(), m.status().name(), m.stage().name(),
                    m.rowCount(), m.byteSize(), m.estimatedScanRows(), record.timezone(), record.conversationId(),
                    m.savedQueryId(), m.origin() == null ? null : m.origin().name(), m.errorCode(), m.errorMessage(),
                    toTimestamp(m.createdAt()), toTimestamp(m.updatedAt()), toTimestamp(m.expiresAt()),
                    record.workerId(), toTimestamp(record.heartbeatAt()), record.attempts());
        } catch (DataIntegrityViolationException e) {
            throw new ReportIdempotencyConflictException("Report insert conflicted with an existing report", e);
        }
    }

    @Override
    public Optional<ReportRecord> findOwned(String tenantId, String actorId, String reportId) {
        try {
            return Optional.ofNullable(jdbc.queryForObject(FIND_OWNED, mapper, reportId, tenantId(tenantId), actorId));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<ReportRecord> findById(String reportId) {
        try {
            return Optional.ofNullable(jdbc.queryForObject(FIND_BY_ID, mapper, reportId));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<ReportRecord> findByIdempotencyKey(String tenantId, String actorId, String key) {
        String normalized = normalizeKey(key);
        if (normalized == null) {
            return Optional.empty();
        }
        try {
            return Optional
                    .ofNullable(jdbc.queryForObject(FIND_IDEMPOTENCY, mapper, tenantId(tenantId), actorId, normalized));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    @Override
    public boolean transition(String reportId, ReportStatus from, ReportStatus to, @Nullable String errorCode,
            @Nullable String errorMessage) {
        int updated = jdbc.update(TRANSITION, to.name(), toTimestamp(Instant.now()), errorCode, errorMessage, reportId,
                from.name());
        return updated > 0;
    }

    @Override
    public void updateProgress(String reportId, ReportStage stage, long rowCount, long byteSize,
            long estimatedScanRows) {
        jdbc.update(UPDATE_PROGRESS, stage.name(), rowCount, byteSize, estimatedScanRows, toTimestamp(Instant.now()),
                reportId);
    }

    @Override
    public List<ReportRecord> listOwned(String tenantId, String actorId, int limit, @Nullable String cursor) {
        int effectiveLimit = Math.max(1, Math.min(limit, 100));
        ReportMetadataRepository.Cursor decoded = ReportMetadataRepository.decodeCursor(cursor);
        if (decoded == null) {
            return jdbc.query(LIST_OWNED_FIRST, mapper, tenantId(tenantId), actorId, effectiveLimit);
        }
        return jdbc.query(LIST_OWNED, mapper, tenantId(tenantId), actorId, toTimestamp(decoded.createdAt()),
                toTimestamp(decoded.createdAt()), decoded.reportId(), effectiveLimit);
    }

    @Override
    public Page queryOwned(String tenantId, String actorId, Query query, Instant now) {
        int effectiveSize = query.size() <= 0 ? 20 : Math.min(Math.max(query.size(), 1), 100);
        int pageIndex = Math.max(query.page(), 0);
        ReportMetadataRepository.Cursor decoded = ReportMetadataRepository.decodeCursor(query.cursor());

        Timestamp nowTs = toTimestamp(now);
        Timestamp soonCutoffTs = toTimestamp(now.plusSeconds(86_400));
        String tId = tenantId(tenantId);

        StringBuilder summarySql = new StringBuilder(
                """
                        SELECT COUNT(*) AS total_count,
                            COALESCE(SUM(CASE WHEN status IN ('QUEUED', 'GENERATING') THEN 1 ELSE 0 END), 0) AS active_count,
                            COALESCE(SUM(CASE WHEN status = 'READY' AND expires_at > ? THEN 1 ELSE 0 END), 0) AS ready_count,
                            COALESCE(SUM(CASE WHEN status = 'READY' AND expires_at > ? THEN byte_size ELSE 0 END), 0) AS ready_bytes,
                            COALESCE(SUM(CASE WHEN status = 'READY' AND expires_at > ? AND expires_at <= ? THEN 1 ELSE 0 END), 0) AS soon_count,
                            COALESCE(SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failed_count
                        FROM nabeh_reports
                        WHERE tenant_id = ? AND actor_id = ? AND status <> 'DELETED'""");
        List<Object> summaryArgs = new ArrayList<>();
        summaryArgs.add(nowTs);
        summaryArgs.add(nowTs);
        summaryArgs.add(nowTs);
        summaryArgs.add(soonCutoffTs);
        summaryArgs.add(tId);
        summaryArgs.add(actorId);
        if (query.savedQueryId() != null && !query.savedQueryId().isBlank()) {
            summarySql.append(" AND saved_query_id = ?");
            summaryArgs.add(query.savedQueryId().trim());
        }
        Summary summary = jdbc.queryForObject(summarySql.toString(),
                (rs, rowNum) -> new Summary(rs.getInt("total_count"), rs.getInt("active_count"),
                        rs.getInt("ready_count"), rs.getLong("ready_bytes"), rs.getInt("soon_count"),
                        rs.getInt("failed_count")),
                summaryArgs.toArray());
        if (summary == null) {
            summary = Summary.empty();
        }

        StringBuilder where = new StringBuilder(" WHERE tenant_id = ? AND actor_id = ? AND status <> 'DELETED'");
        List<Object> args = new ArrayList<>();
        args.add(tId);
        args.add(actorId);

        if (query.savedQueryId() != null && !query.savedQueryId().isBlank()) {
            where.append(" AND saved_query_id = ?");
            args.add(query.savedQueryId().trim());
        }
        String needle = likePattern(query.q());
        if (needle != null) {
            where.append(" AND (LOWER(question) LIKE ? ESCAPE '!' OR LOWER(report_id) LIKE ? ESCAPE '!' OR"
                    + " (error_code IS NOT NULL AND LOWER(error_code) LIKE ? ESCAPE '!') OR"
                    + " (error_message IS NOT NULL AND LOWER(error_message) LIKE ? ESCAPE '!'))");
            args.add(needle);
            args.add(needle);
            args.add(needle);
            args.add(needle);
        }
        if (query.createdFrom() != null) {
            where.append(" AND created_at >= ?");
            args.add(toTimestamp(query.createdFrom()));
        }
        if (query.createdTo() != null) {
            where.append(" AND created_at <= ?");
            args.add(toTimestamp(query.createdTo()));
        }
        switch (query.status()) {
            case null -> {
            }
            case StatusFilter.Active() -> where.append(" AND status IN ('QUEUED', 'GENERATING')");
            case StatusFilter.Ready() -> {
                where.append(" AND status = 'READY' AND expires_at > ?");
                args.add(nowTs);
            }
            case StatusFilter.Expired() -> {
                where.append(" AND status = 'READY' AND expires_at <= ?");
                args.add(nowTs);
            }
            case StatusFilter.Exact(var expected) -> {
                where.append(" AND status = ?");
                args.add(expected.name());
            }
        }
        if (query.origin() != null) {
            if (query.origin() == ReportOrigin.QUESTION) {
                where.append(" AND (origin = 'QUESTION' OR origin IS NULL)");
            } else {
                where.append(" AND origin = ?");
                args.add(query.origin().name());
            }
        }
        if (query.format() != null) {
            where.append(" AND format = ?");
            args.add(query.format().id());
        }
        switch (query.expiry()) {
            case null -> {
            }
            case ACTIVE -> {
                where.append(" AND expires_at > ?");
                args.add(nowTs);
            }
            case SOON -> {
                where.append(" AND status = 'READY' AND expires_at > ? AND expires_at <= ?");
                args.add(nowTs);
                args.add(soonCutoffTs);
            }
            case EXPIRED -> {
                where.append(" AND expires_at <= ?");
                args.add(nowTs);
            }
        }
        if (query.minRows() != null) {
            where.append(" AND row_count >= ?");
            args.add(query.minRows());
        }
        if (query.maxRows() != null) {
            where.append(" AND row_count <= ?");
            args.add(query.maxRows());
        }
        if (query.minBytes() != null) {
            where.append(" AND byte_size >= ?");
            args.add(query.minBytes());
        }
        if (query.maxBytes() != null) {
            where.append(" AND byte_size <= ?");
            args.add(query.maxBytes());
        }

        Integer totalObj = jdbc.queryForObject("SELECT COUNT(*) FROM nabeh_reports" + where, Integer.class,
                args.toArray());
        int total = totalObj == null ? 0 : totalObj;

        List<ReportRecord> items;
        @Nullable
        String nextCursor = null;

        long rawOffset = (long) pageIndex * effectiveSize;
        if (decoded != null) {
            List<Object> cursorArgs = new ArrayList<>(args);
            StringBuilder cursorSql = new StringBuilder("SELECT * FROM nabeh_reports").append(where);
            cursorSql.append(" AND (created_at < ? OR (created_at = ? AND report_id < ?))");
            cursorArgs.add(toTimestamp(decoded.createdAt()));
            cursorArgs.add(toTimestamp(decoded.createdAt()));
            cursorArgs.add(decoded.reportId());
            cursorSql.append(" ORDER BY created_at DESC, report_id DESC LIMIT ?");
            cursorArgs.add(effectiveSize + 1);
            List<ReportRecord> fetched = jdbc.query(cursorSql.toString(), mapper, cursorArgs.toArray());
            if (fetched.size() > effectiveSize) {
                items = List.copyOf(fetched.subList(0, effectiveSize));
                ReportRecord last = items.get(items.size() - 1);
                nextCursor = last.createdAt() + "|" + last.reportId();
            } else {
                items = List.copyOf(fetched);
            }
        } else if (total == 0 || rawOffset >= total) {
            items = List.of();
        } else {
            int offset = (int) rawOffset;
            List<Object> pageArgs = new ArrayList<>(args);
            pageArgs.add(effectiveSize);
            pageArgs.add(offset);
            String pageSql = "SELECT * FROM nabeh_reports" + where + " ORDER BY " + orderByClause(query.sort())
                    + " LIMIT ? OFFSET ?";
            items = List.copyOf(jdbc.query(pageSql, mapper, pageArgs.toArray()));
            boolean defaultCursorOrder = query.sort() == null || query.sort() == SortOrder.CREATED_DESC;
            if (defaultCursorOrder && offset + items.size() < total && !items.isEmpty()) {
                ReportRecord last = items.get(items.size() - 1);
                nextCursor = last.createdAt() + "|" + last.reportId();
            }
        }

        int totalPages = total == 0 ? 0 : (total + effectiveSize - 1) / effectiveSize;
        return new Page(items, nextCursor, pageIndex, effectiveSize, total, totalPages, summary);
    }

    private static String orderByClause(@Nullable SortOrder sort) {
        SortOrder effective = sort == null ? SortOrder.CREATED_DESC : sort;
        return switch (effective) {
            case CREATED_DESC -> "created_at DESC, report_id DESC";
            case CREATED_ASC -> "created_at ASC, report_id ASC";
            case UPDATED_DESC -> "updated_at DESC, report_id DESC";
            case UPDATED_ASC -> "updated_at ASC, report_id ASC";
            case BYTE_SIZE_DESC -> "byte_size DESC, created_at DESC, report_id DESC";
            case BYTE_SIZE_ASC -> "byte_size ASC, created_at DESC, report_id DESC";
            case ROW_COUNT_DESC -> "row_count DESC, created_at DESC, report_id DESC";
            case ROW_COUNT_ASC -> "row_count ASC, created_at DESC, report_id DESC";
            case EXPIRES_ASC -> "expires_at ASC, report_id ASC";
            case EXPIRES_DESC -> "expires_at DESC, report_id DESC";
        };
    }

    private static @Nullable String likePattern(@Nullable String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        String lowered = q.trim().toLowerCase(Locale.ROOT);
        return "%" + lowered.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    @Override
    public int countActive(String tenantId, String actorId) {
        Integer count = jdbc.queryForObject(COUNT_ACTIVE, Integer.class, tenantId(tenantId), actorId);
        return count == null ? 0 : count;
    }

    @Override
    public int countActiveScheduled(String tenantId, String actorId, String scheduleId) {
        Integer count = jdbc.queryForObject(COUNT_ACTIVE_SCHEDULED, Integer.class, tenantId(tenantId), actorId,
                "sched:" + scheduleId + ":%");
        return count == null ? 0 : count;
    }

    @Override
    public int failOrphans(Instant now, Duration grace) {
        return jdbc.update(FAIL_ORPHANS, toTimestamp(now), toTimestamp(now.minus(grace)));
    }

    @Override
    public int heartbeat(String workerId, Instant now) {
        if (workerId == null || workerId.isBlank()) {
            return 0;
        }
        return jdbc.update(HEARTBEAT, toTimestamp(now), workerId);
    }

    @Override
    public List<ReportRecord> findQuiet(Instant now, Duration grace) {
        return jdbc.query(FIND_QUIET, mapper, toTimestamp(now.minus(grace)));
    }

    @Override
    public boolean claimForRecovery(String reportId, int expectedAttempts, String workerId, Instant now,
            Duration grace) {
        return jdbc.update(CLAIM_RECOVERY, workerId, toTimestamp(now), toTimestamp(now), reportId, expectedAttempts,
                toTimestamp(now.minus(grace))) == 1;
    }

    @Override
    public boolean failQuiet(String reportId, int expectedAttempts, Instant now, Duration grace) {
        return jdbc.update(FAIL_QUIET, toTimestamp(now), reportId, expectedAttempts,
                toTimestamp(now.minus(grace))) == 1;
    }

    @Override
    public void abandonRecovery(String reportId, String workerId) {
        jdbc.update(ABANDON_RECOVERY, reportId, workerId);
    }

    @Override
    public List<ReportRecord> findExpired(Instant now) {
        return jdbc.query(FIND_EXPIRED, mapper, toTimestamp(now));
    }

    @Override
    public void purge(String reportId) {
        jdbc.update(PURGE, reportId);
    }

    private static boolean isMySqlFamily(String product) {
        String p = product.toLowerCase(Locale.ROOT);
        return p.contains("mysql") || p.contains("mariadb");
    }

    private static String tenantId(@Nullable String tenantId) {
        return tenantId == null ? "" : tenantId;
    }

    private static @Nullable String normalizeKey(@Nullable String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        return key;
    }

    private static Timestamp toTimestamp(@Nullable Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static final class ReportRowMapper implements RowMapper<ReportRecord> {
        @Override
        public ReportRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
            ReportMetadata metadata = new ReportMetadata(rs.getString("report_id"), nullable(rs, "tenant_id"),
                    rs.getString("actor_id"), rs.getString("question"), ReportFormat.fromId(rs.getString("format")),
                    ReportStatus.valueOf(rs.getString("status")), ReportStage.valueOf(rs.getString("progress_stage")),
                    rs.getLong("row_count"), rs.getLong("byte_size"), rs.getLong("estimated_scan_rows"),
                    toInstant(rs, "created_at"), toInstant(rs, "updated_at"), toInstant(rs, "expires_at"),
                    nullable(rs, "error_code"), nullable(rs, "error_message"), nullable(rs, "saved_query_id"),
                    origin(rs));
            String timezone = nullable(rs, "request_timezone");
            return new ReportRecord(metadata, rs.getString("storage_key"), nullable(rs, "idempotency_key"),
                    timezone == null ? "UTC" : timezone, nullable(rs, "conversation_id"), nullable(rs, "sql_text"),
                    nullable(rs, "worker_id"), toInstant(rs, "heartbeat_at"), rs.getInt("attempts"));
        }

        private static @Nullable ReportOrigin origin(ResultSet rs) throws SQLException {
            String value = nullable(rs, "origin");
            return value == null ? null : ReportOrigin.valueOf(value);
        }

        private static String nullable(ResultSet rs, String column) throws SQLException {
            String value = rs.getString(column);
            return rs.wasNull() ? null : value;
        }

        private static Instant toInstant(ResultSet rs, String column) throws SQLException {
            Timestamp ts = rs.getTimestamp(column);
            return ts == null ? null : ts.toInstant();
        }
    }
}
