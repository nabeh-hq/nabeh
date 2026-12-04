package io.github.nabehhq.nabeh.core.executor;

import java.io.IOException;
import java.sql.SQLException;

import javax.sql.DataSource;

import io.github.nabehhq.nabeh.api.QueryCancellation;

/**
 * Streams query results row-by-row with bounded memory for report mode.
 */
public interface StreamingQueryExecutor {

    /**
     * Stream rows from the given SQL through the consumer.
     *
     * @param dataSource
     *            the reader DataSource
     * @param sql
     *            validated read-only SQL
     * @param limits
     *            fetch size, max rows, timeout, deadline
     * @param consumer
     *            row consumer / renderer
     * @param cancellation
     *            cooperative cancellation token
     *
     * @throws SQLException
     *             on database errors
     * @throws IOException
     *             on sink/render errors
     */
    void stream(DataSource dataSource, String sql, StreamLimits limits, RowStreamConsumer consumer,
            QueryCancellation cancellation) throws SQLException, IOException;
}
