package io.github.nabehhq.nabeh.core.executor;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.nabehhq.nabeh.api.ExecutionTimeoutException;
import io.github.nabehhq.nabeh.api.QueryCancellation;

/**
 * Streaming JDBC executor implementing the dialect cursor matrix (PostgreSQL server-side cursor; MySQL/MariaDB
 * row-by-row; H2 rejected). Holds one reader connection for the duration of the cursor.
 */
public class JdbcStreamingQueryExecutor implements StreamingQueryExecutor {

    private static final Logger log = LoggerFactory.getLogger(JdbcStreamingQueryExecutor.class);

    @Override
    public void stream(DataSource dataSource, String sql, StreamLimits limits, RowStreamConsumer consumer,
            QueryCancellation cancellation) throws SQLException, IOException {
        Objects.requireNonNull(dataSource, "dataSource must not be null");
        Objects.requireNonNull(sql, "sql must not be null");
        Objects.requireNonNull(limits, "limits must not be null");
        Objects.requireNonNull(consumer, "consumer must not be null");
        Objects.requireNonNull(cancellation, "cancellation must not be null");

        if (cancellation.isCancelled()) {
            throw new ExecutionTimeoutException("Database query was cancelled before execution started");
        }

        int effectiveTimeout = limits.statementTimeout() != null ? (int) limits.statementTimeout().getSeconds() : 300;
        if (effectiveTimeout <= 0) {
            effectiveTimeout = 300;
        }

        try (Connection conn = dataSource.getConnection()) {
            ReadOnlySession.enforce(conn);

            Dialect dialect = Dialect.of(conn);
            boolean pg = dialect == Dialect.POSTGRESQL;
            if (pg) {
                conn.setAutoCommit(false);
            }

            try (PreparedStatement stmt = conn.prepareStatement(sql, ResultSet.TYPE_FORWARD_ONLY,
                    ResultSet.CONCUR_READ_ONLY)) {
                stmt.setQueryTimeout(effectiveTimeout);
                stmt.setMaxRows(limits.maxRows() + 1);
                if (pg) {
                    stmt.setFetchSize(limits.fetchSize());
                } else {
                    stmt.setFetchSize(Integer.MIN_VALUE);
                }
                if (cancellation instanceof JdbcQueryCancellation jqc) {
                    jqc.bind(stmt);
                }

                try (ResultSet rs = stmt.executeQuery()) {
                    consumer.accept(new JdbcRowStream(rs, limits, cancellation));
                } finally {
                    if (cancellation instanceof JdbcQueryCancellation jqc) {
                        jqc.unbind();
                    }
                }
                if (pg) {
                    conn.commit();
                }
            } catch (SQLException | IOException | RuntimeException e) {
                if (pg) {
                    try {
                        conn.rollback();
                    } catch (SQLException ignored) {
                    }
                }
                throw e;
            } finally {
                if (pg) {
                    try {
                        conn.setAutoCommit(true);
                    } catch (SQLException ignored) {
                    }
                }
            }
        }
    }
}
