package io.github.nabehhq.nabeh.api;

/**
 * Report lifecycle status.
 * <p>
 * {@code FAILED} always carries an {@code errorCode}; {@code CANCELLED} carries none. {@code DELETED} is terminal for
 * the API; the row is purged by the TTL sweep.
 */
public enum ReportStatus {
    QUEUED, GENERATING, READY, FAILED, CANCELLED, DELETED
}
