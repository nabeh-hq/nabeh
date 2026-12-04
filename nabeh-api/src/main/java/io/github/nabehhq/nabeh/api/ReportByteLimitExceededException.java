package io.github.nabehhq.nabeh.api;

/**
 * Thrown by {@code ReportSink} when a write would cross the configured byte cap. The report is failed with
 * {@code BYTE_LIMIT_EXCEEDED}; the sink is aborted and no file is produced.
 */
public class ReportByteLimitExceededException extends NabehException {

    public ReportByteLimitExceededException(long maxBytes, long attemptedBytes) {
        super("BYTE_LIMIT_EXCEEDED",
                "Report byte cap of " + maxBytes + " bytes would be exceeded by " + attemptedBytes + " bytes");
    }
}
