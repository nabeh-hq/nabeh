package io.github.nabehhq.nabeh.persistence;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;

/**
 * JDBC-backed {@link PaginationCursorStore} supporting PostgreSQL, H2, MySQL, and MariaDB. Uses single-statement atomic
 * SQL updates for {@link #advanceAndGet}.
 */
public class JdbcPaginationCursorStore implements PaginationCursorStore {

    private static final String COLUMNS = "cursor_id, scope_key, conversation_id, is_active, root_question, "
            + "root_sql, base_sql, base_explanation, language, default_page_size, current_offset, "
            + "last_returned_count, total_row_count, has_more, scalar_aggregate, explicit_row_limit, "
            + "order_deterministic, consecutive_pages, created_at_ms, expires_at_ms";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public JdbcPaginationCursorStore(DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    public JdbcPaginationCursorStore(DataSource dataSource, Clock clock) {
        Objects.requireNonNull(dataSource, "dataSource must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.jdbc = new JdbcTemplate(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Override
    public void save(PaginationCursorRecord record, boolean markActive) {
        Objects.requireNonNull(record, "record must not be null");
        transactions.executeWithoutResult(status -> {
            boolean effectiveActive = markActive && record.conversationId() != null;
            if (effectiveActive) {
                jdbc.update(
                        "UPDATE nabeh_continuation_cursor SET is_active = ? "
                                + "WHERE scope_key = ? AND conversation_id = ? AND is_active = ? AND cursor_id <> ?",
                        false, record.scopeKey(), record.conversationId(), true, record.cursorId());
            }
            int updated = jdbc.update(
                    "UPDATE nabeh_continuation_cursor SET conversation_id = ?, is_active = ?, root_question = ?, "
                            + "root_sql = ?, base_sql = ?, base_explanation = ?, language = ?, default_page_size = ?, "
                            + "current_offset = ?, last_returned_count = ?, total_row_count = ?, has_more = ?, "
                            + "scalar_aggregate = ?, explicit_row_limit = ?, order_deterministic = ?, "
                            + "consecutive_pages = ?, created_at_ms = ?, expires_at_ms = ? "
                            + "WHERE scope_key = ? AND cursor_id = ?",
                    ps -> {
                        setNullableString(ps, 1, record.conversationId());
                        ps.setBoolean(2, effectiveActive);
                        ps.setString(3, record.rootQuestion());
                        ps.setString(4, record.rootSql());
                        ps.setString(5, record.baseSql());
                        setNullableString(ps, 6, record.baseExplanation());
                        ps.setString(7, record.language());
                        ps.setInt(8, record.defaultPageSize());
                        ps.setInt(9, record.currentOffset());
                        ps.setInt(10, record.lastReturnedCount());
                        setNullableLong(ps, 11, record.totalRowCount());
                        ps.setBoolean(12, record.hasMore());
                        ps.setBoolean(13, record.scalarAggregate());
                        ps.setBoolean(14, record.explicitRowLimit());
                        ps.setBoolean(15, record.orderDeterministic());
                        ps.setInt(16, record.consecutivePages());
                        ps.setLong(17, record.createdAtMillis());
                        ps.setLong(18, record.expiresAtMillis());
                        ps.setString(19, record.scopeKey());
                        ps.setString(20, record.cursorId());
                    });
            if (updated == 0) {
                jdbc.update("INSERT INTO nabeh_continuation_cursor (" + COLUMNS + ") "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", ps -> {
                            ps.setString(1, record.cursorId());
                            ps.setString(2, record.scopeKey());
                            setNullableString(ps, 3, record.conversationId());
                            ps.setBoolean(4, effectiveActive);
                            ps.setString(5, record.rootQuestion());
                            ps.setString(6, record.rootSql());
                            ps.setString(7, record.baseSql());
                            setNullableString(ps, 8, record.baseExplanation());
                            ps.setString(9, record.language());
                            ps.setInt(10, record.defaultPageSize());
                            ps.setInt(11, record.currentOffset());
                            ps.setInt(12, record.lastReturnedCount());
                            setNullableLong(ps, 13, record.totalRowCount());
                            ps.setBoolean(14, record.hasMore());
                            ps.setBoolean(15, record.scalarAggregate());
                            ps.setBoolean(16, record.explicitRowLimit());
                            ps.setBoolean(17, record.orderDeterministic());
                            ps.setInt(18, record.consecutivePages());
                            ps.setLong(19, record.createdAtMillis());
                            ps.setLong(20, record.expiresAtMillis());
                        });
            }
        });
    }

    @Override
    public Optional<PaginationCursorRecord> findActive(String scopeKey, String conversationId) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        long now = clock.millis();
        List<PaginationCursorRecord> rows = jdbc.query("SELECT " + COLUMNS + " FROM nabeh_continuation_cursor "
                + "WHERE scope_key = ? AND conversation_id = ? AND is_active = ? AND expires_at_ms > ? "
                + "ORDER BY created_at_ms DESC", this::mapRow, scopeKey, conversationId, true, now);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<PaginationCursorRecord> findById(String scopeKey, String cursorId) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        long now = clock.millis();
        List<PaginationCursorRecord> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM nabeh_continuation_cursor "
                        + "WHERE scope_key = ? AND cursor_id = ? AND expires_at_ms > ?",
                this::mapRow, scopeKey, cursorId, now);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<PaginationCursorRecord> advanceAndGet(String scopeKey, String cursorId, int newOffset,
            int returnedCount, int pageSize, @Nullable Long totalRowCount, boolean hasMore,
            boolean updateActivePosition, long newExpiresAtMillis) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        long now = clock.millis();
        return transactions.execute(status -> {
            int updated;
            if (updateActivePosition) {
                updated = jdbc
                        .update("UPDATE nabeh_continuation_cursor SET current_offset = ?, last_returned_count = ?, "
                                + "default_page_size = ?, total_row_count = ?, "
                                + "has_more = ?, consecutive_pages = consecutive_pages + 1, expires_at_ms = ? "
                                + "WHERE scope_key = ? AND cursor_id = ? AND expires_at_ms > ?", ps -> {
                                    ps.setInt(1, newOffset);
                                    ps.setInt(2, returnedCount);
                                    ps.setInt(3, pageSize);
                                    setNullableLong(ps, 4, totalRowCount);
                                    ps.setBoolean(5, hasMore);
                                    ps.setLong(6, newExpiresAtMillis);
                                    ps.setString(7, scopeKey);
                                    ps.setString(8, cursorId);
                                    ps.setLong(9, now);
                                });
            } else {
                // Conditional high-water UPDATE: avoids MySQL/MariaDB left-to-right SET evaluation pitfalls.
                updated = jdbc.update("UPDATE nabeh_continuation_cursor SET current_offset = ?, "
                        + "last_returned_count = ?, has_more = ?, total_row_count = ?, "
                        + "consecutive_pages = consecutive_pages + 1, expires_at_ms = ? "
                        + "WHERE scope_key = ? AND cursor_id = ? AND expires_at_ms > ? "
                        + "AND ? >= current_offset AND ? >= (current_offset + last_returned_count)", ps -> {
                            ps.setInt(1, newOffset);
                            ps.setInt(2, returnedCount);
                            ps.setBoolean(3, hasMore);
                            setNullableLong(ps, 4, totalRowCount);
                            ps.setLong(5, newExpiresAtMillis);
                            ps.setString(6, scopeKey);
                            ps.setString(7, cursorId);
                            ps.setLong(8, now);
                            ps.setInt(9, newOffset);
                            ps.setLong(10, (long) newOffset + returnedCount);
                        });
                if (updated == 0) {
                    updated = jdbc.update(
                            "UPDATE nabeh_continuation_cursor SET " + "total_row_count = COALESCE(?, total_row_count), "
                                    + "consecutive_pages = consecutive_pages + 1, expires_at_ms = ? "
                                    + "WHERE scope_key = ? AND cursor_id = ? AND expires_at_ms > ?",
                            ps -> {
                                setNullableLong(ps, 1, totalRowCount);
                                ps.setLong(2, newExpiresAtMillis);
                                ps.setString(3, scopeKey);
                                ps.setString(4, cursorId);
                                ps.setLong(5, now);
                            });
                }
            }
            if (updated == 0) {
                return Optional.<PaginationCursorRecord> empty();
            }
            List<PaginationCursorRecord> rows = jdbc.query(
                    "SELECT " + COLUMNS + " FROM nabeh_continuation_cursor WHERE scope_key = ? AND cursor_id = ?",
                    this::mapRow, scopeKey, cursorId);
            return rows.isEmpty() ? Optional.<PaginationCursorRecord> empty() : Optional.of(rows.get(0));
        });
    }

    @Override
    public void syncServedRows(String scopeKey, String cursorId, int offset, int servedCount) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(cursorId, "cursorId must not be null");
        long now = clock.millis();
        jdbc.update(
                "UPDATE nabeh_continuation_cursor SET current_offset = ?, last_returned_count = ?, has_more = ? "
                        + "WHERE scope_key = ? AND cursor_id = ? AND expires_at_ms > ?",
                offset, servedCount, true, scopeKey, cursorId, now);
    }

    @Override
    public void clearConversation(String scopeKey, String conversationId) {
        Objects.requireNonNull(scopeKey, "scopeKey must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        jdbc.update("DELETE FROM nabeh_continuation_cursor WHERE scope_key = ? AND conversation_id = ?", scopeKey,
                conversationId);
    }

    @Override
    public int deleteExpired(long nowEpochMillis, int batchLimit) {
        if (batchLimit <= 0) {
            return 0;
        }
        List<String[]> expired = jdbc.query(
                "SELECT scope_key, cursor_id FROM nabeh_continuation_cursor WHERE expires_at_ms <= ? "
                        + "ORDER BY expires_at_ms ASC LIMIT ?",
                (rs, rowNum) -> new String[] { rs.getString(1), rs.getString(2) }, nowEpochMillis, batchLimit);
        if (expired.isEmpty()) {
            return 0;
        }
        int[][] counts = jdbc.batchUpdate("DELETE FROM nabeh_continuation_cursor WHERE scope_key = ? AND cursor_id = ?",
                expired, expired.size(), (ps, pair) -> {
                    ps.setString(1, pair[0]);
                    ps.setString(2, pair[1]);
                });
        int removed = 0;
        for (int[] batch : counts) {
            for (int c : batch) {
                if (c > 0) {
                    removed += c;
                }
            }
        }
        return removed;
    }

    private PaginationCursorRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
        long total = rs.getLong("total_row_count");
        Long totalRowCount = rs.wasNull() ? null : total;
        return new PaginationCursorRecord(rs.getString("cursor_id"), rs.getString("scope_key"),
                rs.getString("conversation_id"), rs.getString("root_question"), rs.getString("root_sql"),
                rs.getString("base_sql"), rs.getString("base_explanation"), rs.getString("language"),
                rs.getInt("default_page_size"), rs.getInt("current_offset"), rs.getInt("last_returned_count"),
                totalRowCount, rs.getBoolean("has_more"), rs.getBoolean("scalar_aggregate"),
                rs.getBoolean("explicit_row_limit"), rs.getBoolean("order_deterministic"),
                rs.getInt("consecutive_pages"), rs.getLong("created_at_ms"), rs.getLong("expires_at_ms"));
    }

    private static void setNullableString(PreparedStatement ps, int index, @Nullable String value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value);
        }
    }

    private static void setNullableLong(PreparedStatement ps, int index, @Nullable Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }
}
