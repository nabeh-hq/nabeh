package io.github.nabehhq.nabeh.core.executor;

import java.io.IOException;
import java.sql.SQLException;

/**
 * Consumes a {@link RowStream}, rendering each row into a {@link ReportSink}.
 */
@FunctionalInterface
public interface RowStreamConsumer {

    /**
     * Consume the entire row stream. Throwing aborts the stream and the report.
     *
     * @param rows
     *            the open row stream
     *
     * @throws SQLException
     *             on database errors
     * @throws IOException
     *             on sink/render errors
     */
    void accept(RowStream rows) throws SQLException, IOException;
}
