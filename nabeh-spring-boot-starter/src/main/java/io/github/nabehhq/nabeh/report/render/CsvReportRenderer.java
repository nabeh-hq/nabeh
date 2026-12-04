package io.github.nabehhq.nabeh.report.render;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.core.executor.RowStream;
import io.github.nabehhq.nabeh.report.storage.ReportSink;

/**
 * Streaming CSV renderer. UTF-8 with BOM, CRLF line endings, RFC 4180 quoting. Type-aware: only values that are
 * actually strings are formula-sanitized; numeric values such as {@code -42} are written raw. The
 * {@link BufferedWriter} flushes every 64 KiB; the sink enforces the byte cap. Temporal values are rendered in the
 * request timezone.
 */
public class CsvReportRenderer implements ReportFormatRenderer {

    private static final char BOM = '\uFEFF';
    private static final int BUFFER_CHARS = 64 * 1024;
    private static final DateTimeFormatter OFFSET_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");

    @Override
    public ReportFormat format() {
        return ReportFormat.CSV;
    }

    @Override
    public String contentType() {
        return ReportFormat.CSV.contentType();
    }

    @Override
    public String extension() {
        return ReportFormat.CSV.extension();
    }

    @Override
    public void render(RowStream rows, ReportSink sink, RenderOptions options) throws SQLException, IOException {
        int columnCount = rows.columnCount();
        ZoneId timezone = options.timezone();
        Writer out = new BufferedWriter(new OutputStreamWriter(sink.out(), StandardCharsets.UTF_8), BUFFER_CHARS);
        try {
            out.write(BOM);
            for (int i = 1; i <= columnCount; i++) {
                if (i > 1) {
                    out.write(',');
                }
                writeField(out, sanitizeHeader(rows.columnLabel(i)));
            }
            out.write("\r\n");

            long rowCount = 0;
            long lastProgress = System.currentTimeMillis();
            while (rows.next()) {
                rowCount++;
                for (int i = 1; i <= columnCount; i++) {
                    if (i > 1) {
                        out.write(',');
                    }
                    writeField(out, cellValue(rows, i, timezone));
                }
                out.write("\r\n");
                long now = System.currentTimeMillis();
                if (options.progress() != null && now - lastProgress >= 2000) {
                    // Flush first so the sink's byte counter reflects the progress
                    // callback's row count.
                    out.flush();
                    options.progress().accept(rowCount, sink.bytesWritten());
                    lastProgress = now;
                }
            }
            out.flush();
            if (options.progress() != null) {
                options.progress().accept(rowCount, sink.bytesWritten());
            }
        } finally {
            // Closing the writer closes the sink's output view and flushes the
            // final partial buffer. The sink owns the underlying file/upload and is
            // committed or aborted by the service, not by the renderer.
            out.close();
        }
    }

    private static String sanitizeHeader(String label) {
        return label == null ? null : SpreadsheetSanitizer.sanitizeStringCell(label);
    }

    private static void writeField(Writer out, String value) throws IOException {
        if (value == null) {
            // Nulls are empty fields, no quotes.
            return;
        }
        if (needsQuoting(value)) {
            out.write('"');
            int start = 0;
            for (int i = 0; i < value.length(); i++) {
                if (value.charAt(i) == '"') {
                    out.write(value, start, i - start);
                    out.write('"');
                    out.write('"');
                    start = i + 1;
                }
            }
            out.write(value, start, value.length() - start);
            out.write('"');
        } else {
            out.write(value);
        }
    }

    private static boolean needsQuoting(String field) {
        for (int i = 0; i < field.length(); i++) {
            char c = field.charAt(i);
            if (c == '"' || c == ',' || c == '\r' || c == '\n') {
                return true;
            }
        }
        return false;
    }

    /**
     * Convert a JDBC value to a CSV field. Sanitization is decided by the runtime Java type, never by the column type
     * name: {@code BigDecimal("-42")} stays numeric, while a {@code VARCHAR} holding {@code "-42"} is prefixed so Excel
     * treats it as text.
     */
    private static String cellValue(RowStream rows, int index, ZoneId timezone) throws SQLException {
        Object value = rows.getObject(index);
        if (value == null) {
            return null;
        }
        if (value instanceof String s) {
            return SpreadsheetSanitizer.sanitizeStringCell(s);
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        if (value instanceof byte[] bytes) {
            return SpreadsheetSanitizer.sanitizeStringCell("base64:" + Base64.getEncoder().encodeToString(bytes));
        }
        if (value instanceof Timestamp ts) {
            return formatInstant(ts.toInstant(), timezone);
        }
        if (value instanceof Instant instant) {
            return formatInstant(instant, timezone);
        }
        if (value instanceof ZonedDateTime zdt) {
            return formatInstant(zdt.toInstant(), timezone);
        }
        if (value instanceof OffsetDateTime odt) {
            return formatInstant(odt.toInstant(), timezone);
        }
        if (value instanceof LocalDateTime ldt) {
            return formatInstant(ldt.atZone(timezone).toInstant(), timezone);
        }
        if (value instanceof Date date) {
            return date.toLocalDate().toString();
        }
        if (value instanceof Time time) {
            return time.toLocalTime().toString();
        }
        if (value instanceof LocalDate localDate) {
            return localDate.toString();
        }
        return SpreadsheetSanitizer.sanitizeStringCell(String.valueOf(value));
    }

    private static String formatInstant(Instant instant, ZoneId timezone) {
        return OFFSET_FORMAT.format(instant.atZone(timezone));
    }
}
