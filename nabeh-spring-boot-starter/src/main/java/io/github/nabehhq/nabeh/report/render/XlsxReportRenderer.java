package io.github.nabehhq.nabeh.report.render;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportRowLimitExceededException;
import io.github.nabehhq.nabeh.core.executor.RowStream;
import io.github.nabehhq.nabeh.report.storage.ReportSink;

/**
 * Heap-bounded XLSX renderer using {@link SXSSFWorkbook} with a 100-row window that spills row XML to temp files. Cell
 * values are written as typed values; a string is written with {@link Cell#setCellValue(String)} and never with
 * {@code setCellFormula}, so no {@code '} prefix is needed (and prefixing would corrupt the data). {@code dispose()}
 * runs in a mandatory {@code finally}.
 */
public class XlsxReportRenderer implements ReportFormatRenderer {

    private static final int WINDOW_SIZE = 100;
    private static final int MAX_COLUMN_WIDTH = 60;
    private static final int MAX_DATA_ROWS = 1_048_575; // Excel limit minus the header row
    private static final long MAX_EXACT_INTEGER = 1L << 53;

    @Override
    public ReportFormat format() {
        return ReportFormat.XLSX;
    }

    @Override
    public String contentType() {
        return ReportFormat.XLSX.contentType();
    }

    @Override
    public String extension() {
        return ReportFormat.XLSX.extension();
    }

    @Override
    public void render(RowStream rows, ReportSink sink, RenderOptions options) throws SQLException, IOException {
        int columnCount = rows.columnCount();
        String[] headers = new String[columnCount];
        for (int i = 1; i <= columnCount; i++) {
            String label = rows.columnLabel(i);
            headers[i - 1] = label == null ? "" : label;
        }

        List<Integer> maxWidths = new ArrayList<>(columnCount);
        for (String header : headers) {
            maxWidths.add(header.length());
        }

        ZoneId timezone = options.timezone();
        SXSSFWorkbook workbook = new SXSSFWorkbook(WINDOW_SIZE);
        try {
            workbook.setCompressTempFiles(true);
            Sheet sheet = workbook.createSheet("Report");
            if (sheet instanceof SXSSFSheet sxss) {
                sxss.setRandomAccessWindowSize(WINDOW_SIZE);
            }

            DateStyle dateStyles = new DateStyle(workbook);

            // Header row: bold, frozen pane
            Row headerRow = sheet.createRow(0);
            CellStyle headerStyle = workbook.createCellStyle();
            Font font = workbook.createFont();
            font.setBold(true);
            headerStyle.setFont(font);
            for (int i = 0; i < columnCount; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers[i]);
                cell.setCellStyle(headerStyle);
                int width = Math.min(maxWidths.get(i), MAX_COLUMN_WIDTH);
                sheet.setColumnWidth(i, Math.max(width * 256 + 256, 256 * 8));
            }
            sheet.createFreezePane(0, 1);

            long rowNum = 1;
            long lastProgress = System.currentTimeMillis();
            while (rows.next()) {
                if (rowNum > MAX_DATA_ROWS) {
                    throw new ReportRowLimitExceededException(MAX_DATA_ROWS, rowNum);
                }
                Row poiRow = sheet.createRow((int) rowNum++);
                for (int i = 1; i <= columnCount; i++) {
                    Object value = rows.getObject(i);
                    Cell cell = poiRow.createCell(i - 1);
                    setCellValue(cell, value, timezone, dateStyles);
                    int len = displayLength(value);
                    int col = i - 1;
                    maxWidths.set(col, Math.max(maxWidths.get(col), len));
                }
                long now = System.currentTimeMillis();
                if (options.progress() != null && now - lastProgress >= 2000) {
                    options.progress().accept(rowNum - 1, sink.bytesWritten());
                    lastProgress = now;
                }
            }
            if (options.progress() != null) {
                options.progress().accept(rowNum - 1, sink.bytesWritten());
            }

            // Apply final column widths (capped)
            for (int i = 0; i < columnCount; i++) {
                int width = Math.min(maxWidths.get(i), MAX_COLUMN_WIDTH);
                sheet.setColumnWidth(i, Math.max(width * 256 + 256, 256 * 8));
            }

            try (OutputStream out = sink.out()) {
                workbook.write(out);
            }
        } finally {
            // SXSSFWorkbook.close() disposes temp files; call dispose() explicitly as
            // well so a failure after close still cannot leak them.
            try {
                workbook.close();
            } finally {
                workbook.dispose();
            }
        }
    }

    private static void setCellValue(Cell cell, Object value, ZoneId timezone, DateStyle styles) {
        if (value == null) {
            cell.setCellValue("");
            return;
        }
        if (value instanceof String s) {
            // setCellValue(String) stores a string cell. Excel does not interpret a
            // leading '=' as a formula unless setCellFormula is called, so the CSV
            // ' prefix would corrupt the value here.
            cell.setCellValue(s);
            return;
        }
        if (value instanceof Number n) {
            setNumberCell(cell, n);
            return;
        }
        if (value instanceof Boolean b) {
            cell.setCellValue(b);
            return;
        }
        if (value instanceof byte[] bytes) {
            cell.setCellValue("base64:" + Base64.getEncoder().encodeToString(bytes));
            return;
        }
        if (value instanceof Timestamp ts) {
            setDateTime(cell, ts.toInstant(), timezone, styles);
            return;
        }
        if (value instanceof Instant instant) {
            setDateTime(cell, instant, timezone, styles);
            return;
        }
        if (value instanceof ZonedDateTime zdt) {
            setDateTime(cell, zdt.toInstant(), timezone, styles);
            return;
        }
        if (value instanceof OffsetDateTime odt) {
            setDateTime(cell, odt.toInstant(), timezone, styles);
            return;
        }
        if (value instanceof LocalDateTime ldt) {
            setDateTime(cell, ldt.atZone(timezone).toInstant(), timezone, styles);
            return;
        }
        if (value instanceof Date date) {
            cell.setCellValue(date.toLocalDate());
            cell.setCellStyle(styles.date());
            return;
        }
        if (value instanceof Time time) {
            // Excel stores a time as a fraction of a day. Cell has no LocalTime
            // overload, so write the fraction and apply a time format.
            cell.setCellValue(time.toLocalTime().toSecondOfDay() / 86_400.0);
            cell.setCellStyle(styles.time());
            return;
        }
        if (value instanceof LocalDate localDate) {
            cell.setCellValue(localDate);
            cell.setCellStyle(styles.date());
            return;
        }
        cell.setCellValue(String.valueOf(value));
    }

    /**
     * Excel numeric cells are IEEE-754 doubles. Keep a numeric cell only when the value is exactly representable;
     * otherwise write text so large ids and high-precision decimals are not silently rounded. CSV writes the exact
     * value either way.
     */
    private static void setNumberCell(Cell cell, Number n) {
        if (n instanceof Double || n instanceof Float) {
            double d = n.doubleValue();
            if (Double.isFinite(d)) {
                cell.setCellValue(d);
            } else {
                cell.setCellValue(n.toString());
            }
            return;
        }
        if (n instanceof BigDecimal decimal) {
            double d = decimal.doubleValue();
            if (Double.isFinite(d) && decimal.compareTo(BigDecimal.valueOf(d)) == 0) {
                cell.setCellValue(d);
            } else {
                cell.setCellValue(decimal.toPlainString());
            }
            return;
        }
        if (n instanceof BigInteger integer) {
            if (integer.abs().compareTo(BigInteger.valueOf(MAX_EXACT_INTEGER)) <= 0) {
                cell.setCellValue(integer.doubleValue());
            } else {
                cell.setCellValue(integer.toString());
            }
            return;
        }
        if (n instanceof Long value) {
            if (value >= -MAX_EXACT_INTEGER && value <= MAX_EXACT_INTEGER) {
                cell.setCellValue(value.doubleValue());
            } else {
                cell.setCellValue(Long.toString(value));
            }
            return;
        }
        if (n instanceof Integer || n instanceof Short || n instanceof Byte) {
            cell.setCellValue(n.doubleValue());
            return;
        }
        cell.setCellValue(n.toString());
    }

    private static void setDateTime(Cell cell, Instant instant, ZoneId timezone, DateStyle styles) {
        // Excel date cells carry no timezone. Convert the instant into the request
        // zone before writing so the displayed wall clock matches CSV.
        cell.setCellValue(LocalDateTime.ofInstant(instant, timezone));
        cell.setCellStyle(styles.dateTime());
    }

    private static int displayLength(Object value) {
        if (value == null) {
            return 0;
        }
        return String.valueOf(value).length();
    }

    /**
     * Date/time cell styles for the workbook. POI renders a numeric date using the style's data format; the value
     * itself is an instant.
     */
    private record DateStyle(CellStyle date, CellStyle dateTime, CellStyle time) {
        DateStyle(Workbook workbook) {
            this(create(workbook, "yyyy-mm-dd"), create(workbook, "yyyy-mm-dd hh:mm:ss"), create(workbook, "hh:mm:ss"));
        }

        private static CellStyle create(Workbook workbook, String format) {
            CellStyle style = workbook.createCellStyle();
            style.setDataFormat(workbook.createDataFormat().getFormat(format));
            return style;
        }
    }
}
