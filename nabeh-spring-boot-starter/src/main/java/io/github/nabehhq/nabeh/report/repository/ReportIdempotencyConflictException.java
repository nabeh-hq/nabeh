package io.github.nabehhq.nabeh.report.repository;

/**
 * Thrown when a report insert loses a concurrent idempotency-key race. The service catches this, re-reads the winning
 * row, and returns its status instead of starting a duplicate job.
 * <p>
 * Unchecked because repository signatures do not advertise it; it is an expected concurrency outcome rather than a
 * caller programming error.
 */
public class ReportIdempotencyConflictException extends RuntimeException {

    public ReportIdempotencyConflictException(String message) {
        super(message);
    }

    public ReportIdempotencyConflictException(String message, Throwable cause) {
        super(message, cause);
    }
}
