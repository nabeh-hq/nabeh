package io.github.nabehhq.nabeh.savedquery.repository;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportStatus;

/**
 * Repository for saved-query favorites. Reads are tenant-scoped but not actor-scoped: the library is shared inside a
 * tenant (§6), while mutation is creator-only and enforced by the service. Tenant is normalized to {@code ""} at this
 * boundary, mirroring {@code ReportMetadataRepository}.
 * <p>
 * Ordering and paging follow the listing sort key {@code (last_used_at DESC, saved_query_id DESC)}; the cursor is
 * {@code instant|id}.
 */
public interface SavedQueryRepository {

    record Cursor(Instant lastUsedAt, String savedQueryId) {
    }

    /** Sealed run-status filter covering concrete statuses and the {@code ATTENTION}/{@code NEVER} facets. */
    sealed interface RunStatusFilter permits RunStatusFilter.Attention, RunStatusFilter.Never, RunStatusFilter.Status {
        record Attention() implements RunStatusFilter {
        }

        record Never() implements RunStatusFilter {
        }

        record Status(ReportStatus status) implements RunStatusFilter {
            public Status {
                Objects.requireNonNull(status, "status must not be null");
            }
        }
    }

    /** Optional server-side filters for listing saved queries inside a tenant. */
    record Filter(@Nullable String q, @Nullable Instant createdFrom, @Nullable Instant createdTo,
            @Nullable Instant updatedFrom, @Nullable Instant updatedTo, @Nullable Instant lastRunFrom,
            @Nullable Instant lastRunTo, @Nullable ReportFormat format, @Nullable String creator,
            @Nullable String mineActorId, @Nullable String excludeActorId, @Nullable RunStatusFilter lastRunStatus,
            boolean needsAttentionOnly) {
        public static Filter empty() {
            return new Filter(null, null, null, null, null, null, null, null, null, null, null, null, false);
        }
    }

    static Cursor decodeCursor(@Nullable String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        int separator = cursor.lastIndexOf('|');
        if (separator <= 0 || separator == cursor.length() - 1) {
            throw new IllegalArgumentException("Invalid saved-query cursor");
        }
        try {
            return new Cursor(Instant.parse(cursor.substring(0, separator)), cursor.substring(separator + 1));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid saved-query cursor", e);
        }
    }

    /**
     * Inserts a new favorite. A unique conflict on {@code (tenant_id, actor_id, sql_hash)} throws
     * {@link SavedQueryConflictException}; the service re-reads the winner and returns it with {@code 200}.
     */
    void save(SavedQueryRecord record);

    /** Tenant-scoped lookup by id. */
    Optional<SavedQueryRecord> findInTenant(@Nullable String tenantId, String savedQueryId);

    /** Primary-key lookup. The ticker's terminal hook has no request tenant. */
    Optional<SavedQueryRecord> findById(String savedQueryId);

    /** Per-creator exact-SQL dedupe lookup. */
    Optional<SavedQueryRecord> findByHash(@Nullable String tenantId, String actorId, String sqlHash);

    /**
     * Listing page ordered by {@code (last_used_at DESC, saved_query_id DESC)}.
     *
     * @param tenantId
     *            tenant (null and blank both mean the deployment-wide library)
     * @param limit
     *            page size, clamped to 1..100 by the implementation
     * @param cursor
     *            {@code instant|id} cursor, or null for the first page
     * @param q
     *            optional filter over {@code name} and {@code actor_id} with {@code LIKE}; {@code %} and {@code _} are
     *            escaped. Never searches {@code sql_text} (§7).
     */
    List<SavedQueryRecord> listInTenant(@Nullable String tenantId, int limit, @Nullable String cursor,
            @Nullable String q);

    /**
     * All tenant rows matching {@code filter}, ordered by {@code (last_used_at DESC, saved_query_id DESC)}. Never
     * searches {@code sql_text}.
     */
    List<SavedQueryRecord> listAllInTenant(@Nullable String tenantId, Filter filter);

    /** Distinct creators present in {@code tenantId}, sorted ascending. */
    List<String> distinctCreatorsInTenant(@Nullable String tenantId);

    /** Count of saved queries in {@code tenantId} that currently need attention. */
    int countAttentionInTenant(@Nullable String tenantId);

    /**
     * Edit path: writes name, SQL + hash, format and {@code updated_at} scoped to the row's own tenant + creator.
     * Run-state columns are never taken from the argument — they either stay as stored ({@code clearRunState=false},
     * rename/format-only edit) or are nulled in the same statement ({@code clearRunState=true}, SQL changed, so the
     * previous result belongs to the old SQL and the card returns to "not run yet", §6.2). Writing them in one
     * statement keeps a concurrent terminal update from interleaving between an update and a separate clear.
     * <p>
     * Throws {@link SavedQueryConflictException} when the new hash duplicates another favorite of the same creator.
     */
    void update(SavedQueryRecord record, boolean clearRunState);

    /**
     * Writes the run-state cache after a successful admission: {@code last_run_at}, {@code last_used_at},
     * {@code last_run_by}, {@code last_report_id}, {@code last_run_status=QUEUED}, and clears the previous error
     * fields. Unconditional by design — it is the first write of a new attempt.
     */
    void recordRunQueued(String savedQueryId, String reportId, String actorId, Instant at);

    /**
     * Terminal run-state write. Applies only while the row's {@code last_report_id} still equals
     * {@code expectedReportId}, so an older run finishing late cannot overwrite a newer run's state (§6.5). Returns
     * false when the condition failed.
     * <p>
     * {@code READY} passes null error fields, clearing any previous failure.
     */
    boolean updateLastRun(String savedQueryId, String expectedReportId, ReportStatus status, @Nullable String errorCode,
            @Nullable String errorMessage);

    /**
     * Records an admission-time guard rejection: {@code last_run_status=FAILED}, the error code and redacted message,
     * {@code last_run_at}/{@code last_used_at}={@code at}, {@code last_run_by}, and {@code last_report_id} cleared (no
     * report was produced). Unconditional — no report id exists to race on.
     */
    void recordRunRejected(String savedQueryId, String actorId, Instant at, String errorCode, String errorMessage);

    /**
     * Startup reconciliation: marks every favorite whose {@code last_run_status} is {@code QUEUED} or
     * {@code GENERATING} as {@code FAILED} with {@code WORKER_RESTARTED}, mirroring the report rows. Returns the rows
     * changed.
     */
    int markStaleRunsFailed(Instant now);

    /** Rows with a non-null {@code last_report_id}; startup reconciliation prunes dangling links. */
    List<SavedQueryRecord> findWithLastReport();

    /** Clears {@code last_report_id} after the linked report was purged or expired. */
    void clearLastReport(String savedQueryId);

    /**
     * Hard delete scoped to tenant + creator. Returns false when no row matched (missing id, or a different
     * tenant/creator); the service has already distinguished "exists but not mine" (403) from "gone" via
     * {@code findInTenant}, and a repeat delete is an idempotent 204 either way (§6.4).
     */
    boolean delete(@Nullable String tenantId, String actorId, String savedQueryId);
}
