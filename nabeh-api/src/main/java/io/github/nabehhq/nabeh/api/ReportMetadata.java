package io.github.nabehhq.nabeh.api;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

/**
 * Public read model for a report. Never exposes {@code storageKey}.
 *
 * @param reportId
 *            stable report identifier
 * @param tenantId
 *            optional tenant (normalized to "" at the repository boundary)
 * @param actorId
 *            caller actor
 * @param question
 *            the exported question
 * @param format
 *            export format id ("csv"/"xlsx")
 * @param status
 *            lifecycle status
 * @param stage
 *            current progress stage
 * @param rowCount
 *            rows rendered so far
 * @param byteSize
 *            bytes written so far
 * @param estimatedScanRows
 *            EXPLAIN estimated scan (diagnostic, not an exact count)
 * @param createdAt
 *            creation instant (UTC)
 * @param updatedAt
 *            last transition instant (UTC)
 * @param expiresAt
 *            TTL expiry instant (UTC)
 * @param errorCode
 *            stable machine-readable error code on FAILED
 * @param errorMessage
 *            user-facing sanitized message on FAILED
 * @param savedQueryId
 *            originating saved-query favorite, when the report was produced by replaying stored SQL (null for question
 *            reports)
 * @param origin
 *            who admitted the report; null on rows written before schedules existed (the UI treats null like
 *            {@code QUESTION})
 */
public record ReportMetadata(String reportId, @Nullable String tenantId, String actorId, String question,
        ReportFormat format, ReportStatus status, ReportStage stage, long rowCount, long byteSize,
        long estimatedScanRows, Instant createdAt, Instant updatedAt, Instant expiresAt, @Nullable String errorCode,
        @Nullable String errorMessage, @Nullable String savedQueryId, @Nullable ReportOrigin origin) {

    /** Compatibility overload for callers that predate saved-query favorites. */
    public ReportMetadata(String reportId, @Nullable String tenantId, String actorId, String question,
            ReportFormat format, ReportStatus status, ReportStage stage, long rowCount, long byteSize,
            long estimatedScanRows, Instant createdAt, Instant updatedAt, Instant expiresAt, @Nullable String errorCode,
            @Nullable String errorMessage) {
        this(reportId, tenantId, actorId, question, format, status, stage, rowCount, byteSize, estimatedScanRows,
                createdAt, updatedAt, expiresAt, errorCode, errorMessage, null, null);
    }

    /** Compatibility overload for callers that predate report origin. */
    public ReportMetadata(String reportId, @Nullable String tenantId, String actorId, String question,
            ReportFormat format, ReportStatus status, ReportStage stage, long rowCount, long byteSize,
            long estimatedScanRows, Instant createdAt, Instant updatedAt, Instant expiresAt, @Nullable String errorCode,
            @Nullable String errorMessage, @Nullable String savedQueryId) {
        this(reportId, tenantId, actorId, question, format, status, stage, rowCount, byteSize, estimatedScanRows,
                createdAt, updatedAt, expiresAt, errorCode, errorMessage, savedQueryId, null);
    }
}
