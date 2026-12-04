package io.github.nabehhq.nabeh.report.render;

import java.io.IOException;
import java.sql.SQLException;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.core.executor.RowStream;
import io.github.nabehhq.nabeh.report.storage.ReportSink;

/**
 * Renders a row stream into a report sink in a specific format.
 */
public interface ReportFormatRenderer {

    ReportFormat format();

    String contentType();

    String extension();

    void render(RowStream rows, ReportSink sink, RenderOptions options) throws SQLException, IOException;
}
