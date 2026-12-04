package io.github.nabehhq.nabeh.report.render;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.report.support.CapturingReportSink;
import io.github.nabehhq.nabeh.report.support.MemoryRowStream;

import static org.assertj.core.api.Assertions.assertThat;

class XlsxReportRendererTest {

    private final XlsxReportRenderer renderer = new XlsxReportRenderer();

    @Test
    void writesPlainStringCellsWithoutFormulaOrPrefix() throws Exception {
        MemoryRowStream rows = new MemoryRowStream(List.of("=header", "Amount", "Note"), List
                .of(List.of("=1+1", -42, "plain"), List.of("+SUM(A1:A2)", 17, "@user"), List.of("-42", 0, "'already")));

        byte[] bytes = render(rows, ZoneId.of("UTC"));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertThat(workbook.getNumberOfSheets()).isEqualTo(1);
            Sheet sheet = workbook.getSheetAt(0);

            Cell header = sheet.getRow(0).getCell(0);
            assertThat(header.getStringCellValue()).isEqualTo("=header");
            assertThat(header.getCellType()).isEqualTo(CellType.STRING);

            Cell dangerous = sheet.getRow(1).getCell(0);
            assertThat(dangerous.getCellType()).isEqualTo(CellType.STRING);
            assertThat(dangerous.getStringCellValue()).isEqualTo("=1+1");

            Cell numeric = sheet.getRow(1).getCell(1);
            assertThat(numeric.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(numeric.getNumericCellValue()).isEqualTo(-42.0);

            assertThat(sheet.getRow(2).getCell(0).getStringCellValue()).isEqualTo("+SUM(A1:A2)");
            assertThat(sheet.getRow(3).getCell(0).getStringCellValue()).isEqualTo("-42");
            assertThat(sheet.getRow(3).getCell(2).getStringCellValue()).isEqualTo("'already");
        }
    }

    @Test
    void preservesNumbersThatCannotBeRepresentedExactlyAsDoubles() throws Exception {
        long unsafeLong = 9_007_199_254_740_993L; // 2^53 + 1
        long safeLong = 9_007_199_254_740_992L; // 2^53
        BigDecimal precise = new BigDecimal("12345678901234567890.123456789");
        BigInteger largeInteger = new BigInteger("123456789012345678901234567890");

        MemoryRowStream rows = new MemoryRowStream(List.of("unsafeLong", "precise", "largeInteger", "safeLong"),
                List.of(Arrays.asList(unsafeLong, precise, largeInteger, safeLong)));

        byte[] bytes = render(rows, ZoneId.of("UTC"));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Row row = workbook.getSheetAt(0).getRow(1);
            assertThat(row.getCell(0).getCellType()).isEqualTo(CellType.STRING);
            assertThat(row.getCell(0).getStringCellValue()).isEqualTo("9007199254740993");

            assertThat(row.getCell(1).getCellType()).isEqualTo(CellType.STRING);
            assertThat(row.getCell(1).getStringCellValue()).isEqualTo("12345678901234567890.123456789");

            assertThat(row.getCell(2).getCellType()).isEqualTo(CellType.STRING);
            assertThat(row.getCell(2).getStringCellValue()).isEqualTo("123456789012345678901234567890");

            assertThat(row.getCell(3).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(row.getCell(3).getNumericCellValue()).isEqualTo(9_007_199_254_740_992d);
        }
    }

    @Test
    void writesTemporalCellsInRequestTimezone() throws Exception {
        MemoryRowStream rows = new MemoryRowStream(List.of("at", "date"),
                List.of(Arrays.asList(Instant.parse("2026-01-01T00:30:00Z"), LocalDate.of(2026, 7, 4))));

        byte[] bytes = render(rows, ZoneId.of("Europe/Berlin"));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Cell at = workbook.getSheetAt(0).getRow(1).getCell(0);
            assertThat(at.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(at.getLocalDateTimeCellValue()).isEqualTo(LocalDateTime.of(2026, 1, 1, 1, 30));

            Cell date = workbook.getSheetAt(0).getRow(1).getCell(1);
            assertThat(date.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(date.getLocalDateTimeCellValue().toLocalDate()).isEqualTo(LocalDate.of(2026, 7, 4));
        }
    }

    @Test
    void emptyResultWritesHeaderOnly() throws Exception {
        MemoryRowStream rows = new MemoryRowStream(List.of("A", "B"), List.of());

        byte[] bytes = render(rows, ZoneId.of("UTC"));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Row header = workbook.getSheetAt(0).getRow(0);
            assertThat(header.getCell(0).getStringCellValue()).isEqualTo("A");
            assertThat(header.getCell(1).getStringCellValue()).isEqualTo("B");
            assertThat(workbook.getSheetAt(0).getPhysicalNumberOfRows()).isEqualTo(1);
        }
    }

    private byte[] render(MemoryRowStream rows, ZoneId zone) throws Exception {
        CapturingReportSink sink = new CapturingReportSink();
        renderer.render(rows, sink, new RenderOptions(zone, 500_000, 0, null));
        sink.commit();
        return sink.bytes();
    }
}
