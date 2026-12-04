package io.github.nabehhq.nabeh.report;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportStatus;

/**
 * Callbacks the report pipeline emits for favorites produced by a saved-query run (§6.5).
 * {@link ReportGenerationService} resolves the tracker lazily through an {@code ObjectProvider} because the
 * implementation ({@code SavedQueryService}) depends on the report service — eager injection would be a cycle. A report
 * with no {@code savedQueryId} never notifies.
 * <p>
 * The favorite's run fields are a cache of the latest attempt, not a history: terminal writes are conditional on the
 * row still pointing at the notifying report, and admission writes unconditionally.
 */
public interface SavedQueryRunTracker {

    /**
     * Emitted after {@code queue.submit} accepts the report — never before, so a failed submission leaves the favorite
     * untouched instead of "Running".
     */
    void queued(String savedQueryId, String reportId, String actorId, Instant at);

    /**
     * Terminal outcome: {@code READY}, {@code FAILED}, {@code CANCELLED}, or {@code DELETED}. Applies only while the
     * favorite's {@code last_report_id} still equals {@code reportId}, so a stale run cannot overwrite a newer one.
     */
    void finished(String savedQueryId, String reportId, ReportStatus status, @Nullable String errorCode,
            @Nullable String errorMessage);

    /**
     * Admission-time guard rejection (§6.3): the attempt failed before any report row existed, so
     * {@code last_report_id} is cleared while the error is kept.
     */
    void rejected(String savedQueryId, String actorId, Instant at, String errorCode, String errorMessage);
}
