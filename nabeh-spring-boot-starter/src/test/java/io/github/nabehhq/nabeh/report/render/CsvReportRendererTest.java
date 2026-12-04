package io.github.nabehhq.nabeh.report.render;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.report.support.CapturingReportSink;
import io.github.nabehhq.nabeh.report.support.MemoryRowStream;

import static org.assertj.core.api.Assertions.assertThat;

class CsvReportRendererTest {

    private final CsvReportRenderer renderer = new CsvReportRenderer();

    @Test
    void writesBomCrlfAndRfc4180Quoting() throws Exception {
        MemoryRowStream rows = new MemoryRowStream(List.of("Name", "Note"),
                List.of(List.of("O'Brien, Jr.", "He said \"hi\", ok"), List.of("line", "a\r\nb")));

        byte[] bytes = render(rows, ZoneId.of("UTC"));
        String text = new String(bytes, StandardCharsets.UTF_8);

        assertThat(text).startsWith("\uFEFFName,Note\r\n");
        assertThat(text).contains("\"O'Brien, Jr.\",\"He said \"\"hi\"\", ok\"\r\n");
        assertThat(text).contains("line,\"a\r\nb\"\r\n");
    }

    @Test
    void sanitizesStringCellsAndHeadersButNotNumbers() throws Exception {
        MemoryRowStream rows = new MemoryRowStream(List.of("=cmd", "Amount", "Text"),
                List.of(List.of("=cmd|' /C calc'!A0", new BigDecimal("-42"), "-42"), List.of("+1", 17, "-42.5"),
                        List.of("-5", BigDecimal.valueOf(5), "@x"), List.of("'=already", 0, "\tTabbed")));

        String text = new String(render(rows, ZoneId.of("UTC")), StandardCharsets.UTF_8);

        assertThat(text).startsWith("\uFEFF'=cmd,Amount,Text\r\n");
        // Numeric BigDecimal stays numeric; string "-42" is prefixed.
        assertThat(text).contains("'=cmd|' /C calc'!A0,-42,'-42\r\n");
        assertThat(text).contains("'+1,17,'-42.5\r\n");
        assertThat(text).contains("'-5,5,'@x\r\n");
        // A value that is already prefixed is not double-wrapped.
        assertThat(text).contains("'=already,0,'\tTabbed\r\n");
    }

    @Test
    void nullsAreEmptyFieldsAndBinaryIsBase64() throws Exception {
        MemoryRowStream rows = new MemoryRowStream(List.of("A", "B", "C"),
                List.of(Arrays.asList("x", null, new byte[] { 1, 2, 3 })));

        String text = new String(render(rows, ZoneId.of("UTC")), StandardCharsets.UTF_8);

        assertThat(text).isEqualTo("\uFEFFA,B,C\r\nx,,base64:AQID\r\n");
    }

    @Test
    void rendersInstantsInRequestTimezone() throws Exception {
        MemoryRowStream rows = new MemoryRowStream(List.of("at"),
                List.of(List.of(Instant.parse("2026-01-01T00:30:00Z"))));

        String text = new String(render(rows, ZoneId.of("Europe/Berlin")), StandardCharsets.UTF_8);

        assertThat(text).isEqualTo("\uFEFFat\r\n2026-01-01T01:30:00.000+01:00\r\n");
    }

    @Test
    void emptyResultWritesHeaderOnly() throws Exception {
        MemoryRowStream rows = new MemoryRowStream(List.of("A", "B"), List.of());

        String text = new String(render(rows, ZoneId.of("UTC")), StandardCharsets.UTF_8);

        assertThat(text).isEqualTo("\uFEFFA,B\r\n");
    }

    @Test
    void reportsProgressWithFinalRowCount() throws Exception {
        MemoryRowStream rows = new MemoryRowStream(List.of("A"), List.of(List.of(1), List.of(2), List.of(3)));
        CapturingReportSink sink = new CapturingReportSink();
        AtomicLong progressRows = new AtomicLong(-1);

        renderer.render(rows, sink,
                new RenderOptions(ZoneId.of("UTC"), 10, 0, (rowCount, byteSize) -> progressRows.set(rowCount)));

        assertThat(progressRows.get()).isEqualTo(3);
        assertThat(sink.bytesWritten()).isGreaterThan(0);
    }

    private byte[] render(MemoryRowStream rows, ZoneId zone) throws Exception {
        CapturingReportSink sink = new CapturingReportSink();
        renderer.render(rows, sink, new RenderOptions(zone, 10_000, 0, null));
        return sink.bytes();
    }
}
