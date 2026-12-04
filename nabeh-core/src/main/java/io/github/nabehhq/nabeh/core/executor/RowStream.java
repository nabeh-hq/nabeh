package io.github.nabehhq.nabeh.core.executor;

import java.sql.SQLException;

import org.jspecify.annotations.Nullable;

/**
 * A forward-only, read-only stream of JDBC rows. Columns are read column-by-column; no {@link java.util.Map} or row
 * object is created, keeping the heap footprint bounded.
 * <p>
 * Implementations check the wall-clock deadline and cancellation flag on each {@link #next()} and throw
 * {@link io.github.nabehhq.nabeh.api.ReportRowLimitExceededException} when a row beyond {@code maxRows} is observed.
 */
public interface RowStream {

    /**
     * Returns {@code true} if another row is available.
     */
    boolean next() throws SQLException;

    /**
     * Returns the number of columns in the current row.
     */
    int columnCount() throws SQLException;

    /**
     * Returns the column label for the given 1-based index.
     */
    String columnLabel(int index) throws SQLException;

    /**
     * Returns the column type name for the given 1-based index.
     */
    String columnTypeName(int index) throws SQLException;

    /**
     * Returns the value of the given 1-based column in the current row.
     */
    @Nullable
    Object getObject(int index) throws SQLException;

    /**
     * Closes the underlying result set and releases the connection.
     */
    void close() throws SQLException;
}
