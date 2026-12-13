package io.github.nabehhq.nabeh.report.web;

import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportRequest;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.repository.ReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;

/**
 * Wire DTOs for the report API. Records keep tenant/actor and storage keys internal; enum values are serialized through
 * their stable wire ids.
 * <p>
 * The controller always returns the full status object, including on {@code 202}. It is a superset of the minimal
 * accepted body and lets the UI poll without a second request.
 */
public final class ReportDtos {

    private ReportDtos() {
    }

    public record CreateRequest(@Nullable String question, @Nullable String format, @Nullable String conversationId,
            @Nullable String timezone, @Nullable String cursor) {
        public CreateRequest(@Nullable String question, @Nullable String format, @Nullable String conversationId,
                @Nullable String timezone) {
            this(question, format, conversationId, timezone, null);
        }

        public ReportRequest toReportRequest() {
            return new ReportRequest(question, format, conversationId, timezone, cursor);
        }
    }

    public record StatusResponse(String reportId, String question, String format, String status, String progressStage,
            long rowCount, long byteSize, long estimatedScanRows, Instant createdAt, Instant updatedAt,
            Instant expiresAt, @Nullable String errorCode, @Nullable String errorMessage, String statusUrl,
            @Nullable String downloadUrl, @Nullable String savedQueryId, @Nullable String origin) {
        public static StatusResponse from(ReportRecord record, String basePath) {
            String statusUrl = basePath + "/api/reports/" + record.reportId();
            String downloadUrl = record.status() == ReportStatus.READY ? statusUrl + "/download" : null;
            return new StatusResponse(record.reportId(), record.question(), record.format().id(),
                    record.status().name(), record.stage().name(), record.rowCount(), record.byteSize(),
                    record.estimatedScanRows(), record.createdAt(), record.updatedAt(), record.expiresAt(),
                    record.errorCode(), record.errorMessage(), statusUrl, downloadUrl, record.savedQueryId(),
                    record.metadata().origin() == null ? null : record.metadata().origin().name());
        }
    }

    public record Summary(int totalCount, int activeCount, int readyCount, long readyBytes, int expiringSoonCount,
            int failedCount) {
        public static Summary from(ReportMetadataRepository.Summary s) {
            return new Summary(s.totalCount(), s.activeCount(), s.readyCount(), s.readyBytes(), s.expiringSoonCount(),
                    s.failedCount());
        }
    }

    public record ListResponse(List<StatusResponse> items, @Nullable String nextCursor, int page, int size, int total,
            int totalPages, @Nullable Summary summary) {
        public ListResponse(List<StatusResponse> items, @Nullable String nextCursor) {
            this(items, nextCursor, 0, items.size(), items.size(), items.isEmpty() ? 0 : 1, null);
        }
    }

    public record CapabilitiesResponse(boolean enabled, List<String> formats, int maxRows, long maxBytes,
            boolean anonymousAllowed, boolean callerAllowed) {
        public static CapabilitiesResponse from(ReportGenerationService.Capabilities capabilities) {
            return new CapabilitiesResponse(capabilities.enabled, capabilities.formats, capabilities.maxRows,
                    capabilities.maxBytes, capabilities.anonymousAllowed, capabilities.callerAllowed);
        }
    }

    public record DownloadTarget(String type, String url) {
    }

    /**
     * Formats an invalid format id defensively; the API never resolves formats by enum {@code name()}.
     */
    public static String formatId(ReportFormat format) {
        return format.id();
    }
}
