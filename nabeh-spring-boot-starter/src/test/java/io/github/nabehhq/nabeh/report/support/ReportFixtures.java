package io.github.nabehhq.nabeh.report.support;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportMetadata;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;

/**
 * Builders for report tests. Defaults are deliberately explicit so a test failure points at the field under test rather
 * than at fixture drift.
 */
public final class ReportFixtures {

    private ReportFixtures() {
    }

    public static ReportMetadata metadata(String reportId, @Nullable String tenantId, String actorId,
            ReportStatus status, ReportStage stage, Instant createdAt) {
        return new ReportMetadata(reportId, tenantId, actorId, "question " + reportId, ReportFormat.CSV, status, stage,
                0, 0, 0, createdAt, createdAt, createdAt.plusSeconds(86_400), null, null);
    }

    public static ReportRecord record(String reportId, @Nullable String tenantId, String actorId, ReportStatus status,
            ReportStage stage, Instant createdAt) {
        return new ReportRecord(metadata(reportId, tenantId, actorId, status, stage, createdAt),
                "tenant/" + reportId + ".csv", null, "UTC", null);
    }

    public static ReportRecord queued(String reportId, @Nullable String tenantId, String actorId, Instant createdAt) {
        return record(reportId, tenantId, actorId, ReportStatus.QUEUED, ReportStage.QUEUED, createdAt);
    }

    public static ReportRecord withIdempotency(ReportRecord record, String key) {
        return new ReportRecord(record.metadata(), record.storageKey(), key, record.timezone(), record.conversationId(),
                record.sql());
    }

    public static ReportRecord withStatus(ReportRecord record, ReportStatus status) {
        ReportMetadata m = record.metadata();
        return record.withMetadata(new ReportMetadata(m.reportId(), m.tenantId(), m.actorId(), m.question(), m.format(),
                status, m.stage(), m.rowCount(), m.byteSize(), m.estimatedScanRows(), m.createdAt(), m.updatedAt(),
                m.expiresAt(), m.errorCode(), m.errorMessage(), m.savedQueryId()));
    }

    /** A report produced by a saved-query favorite: carries the SQL snapshot and link. */
    public static ReportRecord fromSavedQuery(String reportId, @Nullable String tenantId, String actorId,
            String savedQueryId, String sql, ReportStatus status, ReportStage stage, Instant createdAt) {
        ReportMetadata base = metadata(reportId, tenantId, actorId, status, stage, createdAt);
        return new ReportRecord(new ReportMetadata(base.reportId(), base.tenantId(), base.actorId(), base.question(),
                base.format(), base.status(), base.stage(), base.rowCount(), base.byteSize(), base.estimatedScanRows(),
                base.createdAt(), base.updatedAt(), base.expiresAt(), base.errorCode(), base.errorMessage(),
                savedQueryId), "tenant/" + reportId + ".csv", null, "UTC", null, sql);
    }
}
