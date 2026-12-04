package io.github.nabehhq.nabeh.report.repository;

import java.time.Instant;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportMetadata;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;

/**
 * Internal representation of a report row. Wraps the public {@link ReportMetadata} with {@code storageKey},
 * {@code idempotencyKey}, and the request context the worker needs to re-plan the original question (timezone and
 * conversation).
 * <p>
 * This type is never exposed through the API.
 *
 * @param metadata
 *            public read model
 * @param storageKey
 *            opaque object key
 * @param idempotencyKey
 *            optional deduplication key
 * @param timezone
 *            IANA zone id captured at admission (never null; UTC default)
 * @param conversationId
 *            optional conversation id captured at admission
 * @param sql
 *            stored SQL for the saved-query direct path; null for question-based reports, which re-plan in the worker
 * @param workerId
 *            process that admitted the row; null on rows written before the lease existed
 * @param heartbeatAt
 *            last time that process reported the row still running
 * @param attempts
 *            how many times a quiet row has been claimed and started again
 */
public record ReportRecord(ReportMetadata metadata, String storageKey, @Nullable String idempotencyKey, String timezone,
        @Nullable String conversationId, @Nullable String sql, @Nullable String workerId, @Nullable Instant heartbeatAt,
        int attempts) {
    public ReportRecord {
        metadata = Objects.requireNonNull(metadata, "metadata must not be null");
        storageKey = Objects.requireNonNull(storageKey, "storageKey must not be null");
        timezone = timezone == null || timezone.isBlank() ? "UTC" : timezone;
        if (attempts < 0) {
            throw new IllegalArgumentException("attempts must not be negative");
        }
    }

    /** Convenience constructor for callers that do not need planning context. */
    public ReportRecord(ReportMetadata metadata, String storageKey, @Nullable String idempotencyKey) {
        this(metadata, storageKey, idempotencyKey, "UTC", null, null);
    }

    /** Convenience constructor for callers that do not carry stored SQL. */
    public ReportRecord(ReportMetadata metadata, String storageKey, @Nullable String idempotencyKey, String timezone,
            @Nullable String conversationId) {
        this(metadata, storageKey, idempotencyKey, timezone, conversationId, null, null, null, 0);
    }

    /** Convenience constructor for callers that carry stored SQL and no lease. */
    public ReportRecord(ReportMetadata metadata, String storageKey, @Nullable String idempotencyKey, String timezone,
            @Nullable String conversationId, @Nullable String sql) {
        this(metadata, storageKey, idempotencyKey, timezone, conversationId, sql, null, null, 0);
    }

    public String reportId() {
        return metadata.reportId();
    }

    public String tenantId() {
        return metadata.tenantId();
    }

    public String actorId() {
        return metadata.actorId();
    }

    public String question() {
        return metadata.question();
    }

    public ReportFormat format() {
        return metadata.format();
    }

    public ReportStatus status() {
        return metadata.status();
    }

    public ReportStage stage() {
        return metadata.stage();
    }

    public long rowCount() {
        return metadata.rowCount();
    }

    public long byteSize() {
        return metadata.byteSize();
    }

    public long estimatedScanRows() {
        return metadata.estimatedScanRows();
    }

    public Instant createdAt() {
        return metadata.createdAt();
    }

    public Instant updatedAt() {
        return metadata.updatedAt();
    }

    public Instant expiresAt() {
        return metadata.expiresAt();
    }

    @Nullable
    public String errorCode() {
        return metadata.errorCode();
    }

    @Nullable
    public String errorMessage() {
        return metadata.errorMessage();
    }

    /** Originating saved-query favorite, or null for question-based reports. */
    @Nullable
    public String savedQueryId() {
        return metadata.savedQueryId();
    }

    public ReportRecord withMetadata(ReportMetadata updated) {
        return new ReportRecord(updated, storageKey, idempotencyKey, timezone, conversationId, sql, workerId,
                heartbeatAt, attempts);
    }

    public ReportRecord withLease(@Nullable String workerId, @Nullable Instant heartbeatAt) {
        return new ReportRecord(metadata, storageKey, idempotencyKey, timezone, conversationId, sql, workerId,
                heartbeatAt, attempts);
    }

    public ReportRecord withAttempts(int attempts) {
        return new ReportRecord(metadata, storageKey, idempotencyKey, timezone, conversationId, sql, workerId,
                heartbeatAt, attempts);
    }
}
