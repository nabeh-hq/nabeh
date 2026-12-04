package io.github.nabehhq.nabeh.api;

/**
 * Thrown when the streaming executor observes a row beyond the report row cap ({@code maxRows + 1}). The report is
 * failed with {@code ROW_LIMIT_EXCEEDED}; no file is produced.
 */
public class ReportRowLimitExceededException extends NabehException {

    public ReportRowLimitExceededException(long maxRows, long observedRows) {
        super("ROW_LIMIT_EXCEEDED", "Report row cap of " + maxRows + " exceeded; observed " + observedRows + " rows");
    }
}
