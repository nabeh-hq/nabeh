package io.github.nabehhq.nabeh.report.render;

import java.time.ZoneId;
import java.util.function.BiConsumer;

import org.jspecify.annotations.Nullable;

/**
 * Rendering options carried into {@link ReportFormatRenderer#render}.
 *
 * @param timezone
 *            request timezone (UTC default) for temporal cells
 * @param maxRows
 *            row cap for progress tracking
 * @param estimatedScanRows
 *            EXPLAIN estimated scan (diagnostic)
 * @param progress
 *            optional callback invoked periodically with (rowCount, byteSize)
 */
public record RenderOptions(ZoneId timezone, long maxRows, long estimatedScanRows,
        @Nullable BiConsumer<Long, Long> progress) {
    public RenderOptions {
        timezone = timezone != null ? timezone : ZoneId.of("UTC");
    }
}
