package io.github.nabehhq.nabeh.core.executor;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Instant;
import java.util.Objects;

import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.ReportRowLimitExceededException;

/**
 * JDBC-backed {@link RowStream}: reads columns one at a time, no row maps, with deadline/cancellation/row-cap checks on
 * every {@link #next()}.
 */
class JdbcRowStream implements RowStream {

    private final ResultSet rs;
    private final ResultSetMetaData meta;
    private final int columnCount;
    private final int maxRows;
    private final Instant deadline;
    private final QueryCancellation cancellation;
    private long rowsRead;

    private boolean currentRowValid;

    JdbcRowStream(ResultSet rs, StreamLimits limits, QueryCancellation cancellation) throws SQLException {
        this.rs = Objects.requireNonNull(rs, "resultSet must not be null");
        this.meta = rs.getMetaData();
        this.columnCount = meta.getColumnCount();
        this.maxRows = limits.maxRows();
        this.deadline = limits.deadline();
        this.cancellation = cancellation;
        this.rowsRead = 0;
        this.currentRowValid = false;
    }

    @Override
    public boolean next() throws SQLException {
        if (deadline != null && Instant.now().isAfter(deadline)) {
            throw new SQLTimeoutException("Report job deadline exceeded");
        }
        if (cancellation != null && cancellation.isCancelled()) {
            throw new SQLTimeoutException("Query was cancelled");
        }

        boolean hasNext = rs.next();
        if (!hasNext) {
            currentRowValid = false;
            return false;
        }

        rowsRead++;
        if (rowsRead > maxRows) {
            throw new ReportRowLimitExceededException(maxRows, rowsRead);
        }

        currentRowValid = true;
        return true;
    }

    @Override
    public int columnCount() throws SQLException {
        return columnCount;
    }

    @Override
    public String columnLabel(int index) throws SQLException {
        return meta.getColumnLabel(index);
    }

    @Override
    public String columnTypeName(int index) throws SQLException {
        return meta.getColumnTypeName(index);
    }

    @Override
    public Object getObject(int index) throws SQLException {
        checkOpen();
        return rs.getObject(index);
    }

    @Override
    public void close() throws SQLException {
        try {
            if (rs != null) {
                rs.close();
            }
        } finally {
            currentRowValid = false;
        }
    }

    private void checkOpen() throws SQLException {
        if (!currentRowValid) {
            throw new SQLException("No current row");
        }
    }
}
