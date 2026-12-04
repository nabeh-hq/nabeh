package io.github.nabehhq.nabeh.audit;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import io.github.nabehhq.nabeh.api.AskOrigin;

/**
 * JDBC audit on the shared persistence datasource. Schema creation is optional so an operator can own the DDL.
 */
public class JdbcAskAudit implements AskAudit {

    private static final Logger log = LoggerFactory.getLogger(JdbcAskAudit.class);
    static final String TABLE = "nabeh_ask_audit";
    private static final int BATCH = 1000;

    private final JdbcTemplate jdbc;
    private final Dialect dialect;

    public JdbcAskAudit(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.dialect = dialect(dataSource);
    }

    @Override
    public void record(AskAuditRecord record) {
        AskAuditRecord fitted = AskAuditRecords.fit(record, log);
        jdbc.update(
                "INSERT INTO " + TABLE + " ("
                        + "audit_id, session_id, tenant_id, actor_id, question, sql_text, explanation, answer, "
                        + "language, outcome, cancelled, error_type, error_message, row_count, cached, use_cache, "
                        + "answer_requested, origin, warnings_json, stage_timings_json, timezone, created_at"
                        + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                fitted.auditId(), fitted.sessionId(), fitted.tenantId(), fitted.actorId(), fitted.question(),
                fitted.sqlText(), fitted.explanation(), fitted.answer(), fitted.language(), fitted.outcome().name(),
                fitted.cancelled(), fitted.errorType(), fitted.errorMessage(), fitted.rowCount(), fitted.cached(),
                fitted.useCache(), fitted.answerRequested().name(), fitted.origin().name(), fitted.warningsJson(),
                fitted.stageTimingsJson(), fitted.timezone(), Timestamp.from(fitted.createdAt()));
    }

    @Override
    public int deleteExpired(Instant cutoff) {
        Timestamp stamp = Timestamp.from(cutoff);
        String sql = switch (dialect) {
            case MYSQL, MARIADB -> "DELETE FROM " + TABLE + " WHERE created_at < ? ORDER BY created_at LIMIT " + BATCH;
            case POSTGRESQL, H2 ->
                    "DELETE FROM " + TABLE + " WHERE audit_id IN (" + "SELECT audit_id FROM (" + "SELECT audit_id FROM "
                            + TABLE + " WHERE created_at < ? ORDER BY created_at LIMIT " + BATCH + ") expired)";
        };
        int removed = 0;
        while (true) {
            int batch = jdbc.update(sql, stamp);
            removed += batch;
            if (batch < BATCH) {
                return removed;
            }
        }
    }

    @Override
    public List<AskAuditRecord> list() {
        return jdbc.query("SELECT audit_id, session_id, tenant_id, actor_id, question, sql_text, explanation, answer, "
                + "language, outcome, cancelled, error_type, error_message, row_count, cached, use_cache, "
                + "answer_requested, origin, warnings_json, stage_timings_json, timezone, created_at " + "FROM " + TABLE
                + " ORDER BY created_at, audit_id", mapper());
    }

    private static RowMapper<AskAuditRecord> mapper() {
        return (rs, rowNum) -> new AskAuditRecord(rs.getString("audit_id"), rs.getString("session_id"),
                rs.getString("tenant_id"), rs.getString("actor_id"), rs.getString("question"), rs.getString("sql_text"),
                rs.getString("explanation"), rs.getString("answer"), rs.getString("language"),
                AskAuditOutcome.valueOf(rs.getString("outcome")), rs.getBoolean("cancelled"),
                rs.getString("error_type"), rs.getString("error_message"), intOrNull(rs, "row_count"),
                rs.getBoolean("cached"), rs.getBoolean("use_cache"),
                AnswerRequested.valueOf(rs.getString("answer_requested")), AskOrigin.valueOf(rs.getString("origin")),
                rs.getString("warnings_json"), rs.getString("stage_timings_json"), rs.getString("timezone"),
                rs.getTimestamp("created_at").toInstant());
    }

    private static @Nullable Integer intOrNull(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Dialect dialect(DataSource dataSource) {
        try (var connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            String normalized = product == null ? "" : product.toUpperCase(Locale.ROOT);
            if (normalized.contains("POSTGRES")) {
                return Dialect.POSTGRESQL;
            }
            if (normalized.contains("H2")) {
                return Dialect.H2;
            }
            if (normalized.contains("MARIADB")) {
                return Dialect.MARIADB;
            }
            if (normalized.contains("MYSQL")) {
                return Dialect.MYSQL;
            }
            throw new UnsupportedDialectException(product);
        } catch (SQLException ex) {
            throw new IllegalStateException("Unable to inspect the persistence datasource dialect", ex);
        }
    }

    /** The persistence database is not one the audit table can be created on. Startup must stop. */
    static final class UnsupportedDialectException extends IllegalStateException {
        UnsupportedDialectException(String product) {
            super("Unsupported JDBC dialect for ask audit: " + product
                    + ". Supported products are PostgreSQL, H2, MySQL and MariaDB.");
        }
    }

    private enum Dialect {
        POSTGRESQL, H2, MYSQL, MARIADB
    }
}
