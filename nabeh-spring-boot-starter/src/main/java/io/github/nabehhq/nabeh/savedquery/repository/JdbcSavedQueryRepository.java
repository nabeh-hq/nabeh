package io.github.nabehhq.nabeh.savedquery.repository;

import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SavedQuery;

/**
 * JDBC-backed saved-query repository on the writable persistence DataSource.
 * <p>
 * Schema is created exactly as in §5.1 of the saved-queries design: dialect-aware
 * ({@code MEDIUMTEXT}/{@code TIMESTAMP(6)} on MySQL/MariaDB, {@code TEXT}/{@code TIMESTAMP} elsewhere), keys inline on
 * MySQL because it does not support {@code CREATE INDEX IF NOT EXISTS} on all supported versions, and
 * {@code CREATE [UNIQUE] INDEX IF NOT EXISTS} everywhere else. The unique {@code (tenant_id, actor_id, sql_hash)} index
 * is the dedupe and race target.
 */
public class JdbcSavedQueryRepository implements SavedQueryRepository {

    private static final String TABLE = "nabeh_saved_queries";

    private static final String INSERT = """
            INSERT INTO nabeh_saved_queries (saved_query_id, tenant_id, actor_id, name, sql_text, sql_hash,
                format, created_at, updated_at, last_used_at, last_run_at, last_report_id, last_run_by,
                last_run_status, last_error_code, last_error_message)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";

    private static final String FIND_IN_TENANT = """
            SELECT * FROM nabeh_saved_queries WHERE saved_query_id = ? AND tenant_id = ?""";

    private static final String FIND_BY_HASH = """
            SELECT * FROM nabeh_saved_queries WHERE tenant_id = ? AND actor_id = ? AND sql_hash = ?""";

    private static final String LIST_PREFIX = """
            SELECT * FROM nabeh_saved_queries WHERE tenant_id = ?""";

    // %s carries the run-state clear, appended only when the stored SQL changed.
    private static final String UPDATE_EDIT = """
            UPDATE nabeh_saved_queries SET name = ?, sql_text = ?, sql_hash = ?, format = ?, updated_at = ?%s
            WHERE saved_query_id = ? AND tenant_id = ? AND actor_id = ?""";

    private static final String UPDATE_META_EDIT = UPDATE_EDIT.formatted("");

    private static final String UPDATE_SQL_EDIT = UPDATE_EDIT
            .formatted(",\n        last_run_at = NULL, last_report_id = NULL, last_run_by = NULL,"
                    + " last_run_status = NULL, last_error_code = NULL, last_error_message = NULL");

    private static final String RECORD_QUEUED = """
            UPDATE nabeh_saved_queries SET last_used_at = ?, last_run_at = ?, last_report_id = ?,
                last_run_by = ?, last_run_status = 'QUEUED', last_error_code = NULL, last_error_message = NULL
            WHERE saved_query_id = ?""";

    private static final String UPDATE_LAST_RUN = """
            UPDATE nabeh_saved_queries SET last_run_status = ?, last_error_code = ?, last_error_message = ?
            WHERE saved_query_id = ? AND last_report_id = ?""";

    private static final String RECORD_REJECTED = """
            UPDATE nabeh_saved_queries SET last_used_at = ?, last_run_at = ?, last_report_id = NULL,
                last_run_by = ?, last_run_status = 'FAILED', last_error_code = ?, last_error_message = ?
            WHERE saved_query_id = ?""";

    private static final String MARK_STALE = """
            UPDATE nabeh_saved_queries SET last_run_status = 'FAILED', last_error_code = 'WORKER_RESTARTED',
                last_error_message = 'Report worker restarted; job was interrupted'
            WHERE last_run_status IN ('QUEUED', 'GENERATING')""";

    private static final String FIND_WITH_LAST_REPORT = """
            SELECT * FROM nabeh_saved_queries WHERE last_report_id IS NOT NULL""";

    private static final String CLEAR_LAST_REPORT = """
            UPDATE nabeh_saved_queries SET last_report_id = NULL WHERE saved_query_id = ?""";

    private static final String DELETE = """
            DELETE FROM nabeh_saved_queries WHERE saved_query_id = ? AND tenant_id = ? AND actor_id = ?""";

    private final JdbcTemplate jdbc;
    private final RowMapper<SavedQueryRecord> mapper = new SavedQueryRowMapper();

    public JdbcSavedQueryRepository(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public void save(SavedQueryRecord record) {
        SavedQuery query = record.query();
        try {
            jdbc.update(INSERT, query.savedQueryId(), tenantId(query.tenantId()), query.actorId(), query.name(),
                    query.sql(), record.sqlHash(), query.format().id(), toTimestamp(query.createdAt()),
                    toTimestamp(query.updatedAt()), toTimestamp(query.lastUsedAt()), toTimestamp(query.lastRunAt()),
                    query.lastReportId(), query.lastRunBy(), statusName(query.lastRunStatus()), query.lastErrorCode(),
                    query.lastErrorMessage());
        } catch (DataIntegrityViolationException e) {
            throw new SavedQueryConflictException("Saved query insert conflicted with an existing favorite", e);
        }
    }

    @Override
    public Optional<SavedQueryRecord> findInTenant(@Nullable String tenantId, String savedQueryId) {
        try {
            return Optional.ofNullable(jdbc.queryForObject(FIND_IN_TENANT, mapper, savedQueryId, tenantId(tenantId)));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<SavedQueryRecord> findById(String savedQueryId) {
        try {
            return Optional.ofNullable(jdbc.queryForObject("SELECT * FROM nabeh_saved_queries WHERE saved_query_id = ?",
                    mapper, savedQueryId));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<SavedQueryRecord> findByHash(@Nullable String tenantId, String actorId, String sqlHash) {
        try {
            return Optional.ofNullable(jdbc.queryForObject(FIND_BY_HASH, mapper, tenantId(tenantId), actorId, sqlHash));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    @Override
    public List<SavedQueryRecord> listInTenant(@Nullable String tenantId, int limit, @Nullable String cursor,
            @Nullable String q) {
        int effectiveLimit = Math.max(1, Math.min(limit, 100));
        SavedQueryRepository.Cursor decoded = SavedQueryRepository.decodeCursor(cursor);
        StringBuilder sql = new StringBuilder(LIST_PREFIX);
        List<Object> args = new ArrayList<>();
        args.add(tenantId(tenantId));
        String needle = likePattern(q);
        if (needle != null) {
            sql.append(" AND (LOWER(name) LIKE ? ESCAPE '!' OR LOWER(actor_id) LIKE ? ESCAPE '!')");
            args.add(needle);
            args.add(needle);
        }
        if (decoded != null) {
            sql.append(" AND (last_used_at < ? OR (last_used_at = ? AND saved_query_id < ?))");
            args.add(toTimestamp(decoded.lastUsedAt()));
            args.add(toTimestamp(decoded.lastUsedAt()));
            args.add(decoded.savedQueryId());
        }
        sql.append(" ORDER BY last_used_at DESC, saved_query_id DESC LIMIT ?");
        args.add(effectiveLimit);
        return jdbc.query(sql.toString(), mapper, args.toArray());
    }

    @Override
    public List<SavedQueryRecord> listAllInTenant(@Nullable String tenantId, Filter filter) {
        StringBuilder sql = new StringBuilder(LIST_PREFIX);
        List<Object> args = new ArrayList<>();
        args.add(tenantId(tenantId));
        String needle = likePattern(filter.q());
        if (needle != null) {
            sql.append(" AND (LOWER(name) LIKE ? ESCAPE '!' OR LOWER(actor_id) LIKE ? ESCAPE '!')");
            args.add(needle);
            args.add(needle);
        }
        if (filter.createdFrom() != null) {
            sql.append(" AND created_at >= ?");
            args.add(toTimestamp(filter.createdFrom()));
        }
        if (filter.createdTo() != null) {
            sql.append(" AND created_at <= ?");
            args.add(toTimestamp(filter.createdTo()));
        }
        if (filter.updatedFrom() != null) {
            sql.append(" AND updated_at >= ?");
            args.add(toTimestamp(filter.updatedFrom()));
        }
        if (filter.updatedTo() != null) {
            sql.append(" AND updated_at <= ?");
            args.add(toTimestamp(filter.updatedTo()));
        }
        if (filter.lastRunFrom() != null) {
            sql.append(" AND last_run_at IS NOT NULL AND last_run_at >= ?");
            args.add(toTimestamp(filter.lastRunFrom()));
        }
        if (filter.lastRunTo() != null) {
            sql.append(" AND last_run_at IS NOT NULL AND last_run_at <= ?");
            args.add(toTimestamp(filter.lastRunTo()));
        }
        if (filter.format() != null) {
            sql.append(" AND format = ?");
            args.add(filter.format().id());
        }
        if (filter.creator() != null && !filter.creator().isBlank()) {
            sql.append(" AND LOWER(actor_id) = ?");
            args.add(filter.creator().trim().toLowerCase(Locale.ROOT));
        }
        if (filter.mineActorId() != null && !filter.mineActorId().isBlank()) {
            sql.append(" AND actor_id = ?");
            args.add(filter.mineActorId());
        }
        if (filter.excludeActorId() != null && !filter.excludeActorId().isBlank()) {
            sql.append(" AND actor_id <> ?");
            args.add(filter.excludeActorId());
        }
        if (filter.needsAttentionOnly()) {
            sql.append(
                    " AND last_run_status = 'FAILED' AND last_error_code IN ('QUERY_REJECTED', 'SQL_SCHEMA_MISMATCH')");
        }
        switch (filter.lastRunStatus()) {
            case null -> {
            }
            case RunStatusFilter.Attention() -> {
                if (!filter.needsAttentionOnly()) {
                    sql.append(" AND last_run_status = 'FAILED'"
                            + " AND last_error_code IN ('QUERY_REJECTED', 'SQL_SCHEMA_MISMATCH')");
                }
            }
            case RunStatusFilter.Never() -> sql.append(" AND last_run_status IS NULL");
            case RunStatusFilter.Status(var status) -> {
                sql.append(" AND last_run_status = ?");
                args.add(status.name());
            }
        }
        sql.append(" ORDER BY last_used_at DESC, saved_query_id DESC");
        return jdbc.query(sql.toString(), mapper, args.toArray());
    }

    @Override
    public List<String> distinctCreatorsInTenant(@Nullable String tenantId) {
        return jdbc.query("SELECT DISTINCT actor_id FROM nabeh_saved_queries WHERE tenant_id = ? ORDER BY actor_id ASC",
                (rs, rowNum) -> rs.getString(1), tenantId(tenantId));
    }

    @Override
    public int countAttentionInTenant(@Nullable String tenantId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM nabeh_saved_queries WHERE tenant_id = ?"
                + " AND last_run_status = 'FAILED' AND last_error_code IN ('QUERY_REJECTED', 'SQL_SCHEMA_MISMATCH')",
                Integer.class, tenantId(tenantId));
        return count == null ? 0 : count;
    }

    @Override
    public void update(SavedQueryRecord record, boolean clearRunState) {
        SavedQuery target = record.query();
        String sql = clearRunState ? UPDATE_SQL_EDIT : UPDATE_META_EDIT;
        try {
            jdbc.update(sql, target.name(), target.sql(), record.sqlHash(), target.format().id(),
                    toTimestamp(target.updatedAt()), target.savedQueryId(), tenantId(target.tenantId()),
                    target.actorId());
        } catch (DataIntegrityViolationException e) {
            throw new SavedQueryConflictException("Saved query update conflicted with an existing favorite", e);
        }
    }

    @Override
    public void recordRunQueued(String savedQueryId, String reportId, String actorId, Instant at) {
        jdbc.update(RECORD_QUEUED, toTimestamp(at), toTimestamp(at), reportId, actorId, savedQueryId);
    }

    @Override
    public boolean updateLastRun(String savedQueryId, String expectedReportId, ReportStatus status,
            @Nullable String errorCode, @Nullable String errorMessage) {
        return jdbc.update(UPDATE_LAST_RUN, status.name(), errorCode, errorMessage, savedQueryId, expectedReportId) > 0;
    }

    @Override
    public void recordRunRejected(String savedQueryId, String actorId, Instant at, String errorCode,
            String errorMessage) {
        jdbc.update(RECORD_REJECTED, toTimestamp(at), toTimestamp(at), actorId, errorCode, errorMessage, savedQueryId);
    }

    @Override
    public int markStaleRunsFailed(Instant now) {
        // `now` is part of the design surface (symmetry with failOrphans(now)); the
        // favorite's timestamps keep their admission semantics and are not moved —
        // matching the report rows, which also only flip status + error fields.
        return jdbc.update(MARK_STALE);
    }

    @Override
    public List<SavedQueryRecord> findWithLastReport() {
        return jdbc.query(FIND_WITH_LAST_REPORT, mapper);
    }

    @Override
    public void clearLastReport(String savedQueryId) {
        jdbc.update(CLEAR_LAST_REPORT, savedQueryId);
    }

    @Override
    public boolean delete(@Nullable String tenantId, String actorId, String savedQueryId) {
        if (findInTenant(tenantId, savedQueryId).filter(row -> row.query().actorId().equals(actorId)).isEmpty()) {
            return false;
        }
        return jdbc.update(DELETE, savedQueryId, tenantId(tenantId), actorId) > 0;
    }

    private static @Nullable String likePattern(@Nullable String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        String lowered = q.toLowerCase(Locale.ROOT);
        return "%" + lowered.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static String tenantId(@Nullable String tenantId) {
        return tenantId == null ? "" : tenantId;
    }

    private static @Nullable String statusName(@Nullable ReportStatus status) {
        return status == null ? null : status.name();
    }

    private static Timestamp toTimestamp(@Nullable Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private void ensureIndex(String table, String name, String ddl) {
        if (!indexExists(table, name)) {
            jdbc.execute(ddl);
        }
    }

    private boolean indexExists(String table, String name) {
        Boolean found = jdbc.execute((ConnectionCallback<Boolean>) conn -> {
            DatabaseMetaData meta = conn.getMetaData();
            for (String candidate : List.of(table, table.toUpperCase(Locale.ROOT), table.toLowerCase(Locale.ROOT))) {
                try (ResultSet rs = meta.getIndexInfo(conn.getCatalog(), null, candidate, false, false)) {
                    while (rs.next()) {
                        String index = rs.getString("INDEX_NAME");
                        if (index != null && index.equalsIgnoreCase(name)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        });
        return Boolean.TRUE.equals(found);
    }

    private static final class SavedQueryRowMapper implements RowMapper<SavedQueryRecord> {
        @Override
        public SavedQueryRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
            SavedQuery query = new SavedQuery(rs.getString("saved_query_id"), nullable(rs, "tenant_id"),
                    rs.getString("actor_id"), rs.getString("name"), nullable(rs, "sql_text"),
                    ReportFormat.fromId(rs.getString("format")), toInstant(rs, "created_at"),
                    toInstant(rs, "updated_at"), toInstant(rs, "last_used_at"), toInstant(rs, "last_run_at"),
                    nullable(rs, "last_report_id"), nullable(rs, "last_run_by"), status(rs, "last_run_status"),
                    nullable(rs, "last_error_code"), nullable(rs, "last_error_message"), false);
            return new SavedQueryRecord(query, rs.getString("sql_hash"));
        }

        private static @Nullable ReportStatus status(ResultSet rs, String column) throws SQLException {
            String value = nullable(rs, column);
            return value == null ? null : ReportStatus.valueOf(value);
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
