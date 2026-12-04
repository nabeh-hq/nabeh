package io.github.nabehhq.nabeh.api;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

/**
 * Public read model for a saved-query favorite: a named, stored SQL statement that can be re-run against live data as a
 * report without an LLM call.
 * <p>
 * {@code schedule} is null when the favorite has never been given a cron. Turning a schedule off or pausing it keeps
 * the definition on this object.
 *
 * @param savedQueryId
 *            stable favorite identifier
 * @param tenantId
 *            optional tenant ("" when the library is deployment-wide)
 * @param actorId
 *            creator; only this actor may rename, edit, or delete
 * @param name
 *            display name (trimmed, non-blank, <= 120 chars)
 * @param sql
 *            the guard-sanitised stored statement; null when redacted for a non-creator whose statement now violates
 *            {@code COLUMN_DENIED}/{@code STAR_SELECT_DENIED} (§10)
 * @param format
 *            preferred export format for runs
 * @param createdAt
 *            creation instant (UTC)
 * @param updatedAt
 *            last edit instant (UTC)
 * @param lastUsedAt
 *            insert plus every run attempt; list sort key
 * @param lastRunAt
 *            last admission instant, when one exists
 * @param lastReportId
 *            latest report; only returned to that report's actor
 * @param lastRunBy
 *            actor of the latest run attempt
 * @param lastRunStatus
 *            latest run status ({@code ReportStatus}), when one exists
 * @param lastErrorCode
 *            stable error code of the latest failed attempt
 * @param lastErrorMessage
 *            sanitised, non-sensitive failure summary
 * @param sqlRedacted
 *            true when {@code sql} was withheld for this caller
 */
public record SavedQuery(String savedQueryId, @Nullable String tenantId, String actorId, String name,
        @Nullable String sql, ReportFormat format, Instant createdAt, Instant updatedAt, Instant lastUsedAt,
        @Nullable Instant lastRunAt, @Nullable String lastReportId, @Nullable String lastRunBy,
        @Nullable ReportStatus lastRunStatus, @Nullable String lastErrorCode, @Nullable String lastErrorMessage,
        boolean sqlRedacted) {

    /** True when the favorite's latest attempt ended in a state that needs a SQL fix. */
    public boolean needsAttention() {
        return lastRunStatus == ReportStatus.FAILED && lastErrorCode != null
                && (lastErrorCode.equals("QUERY_REJECTED") || lastErrorCode.equals("SQL_SCHEMA_MISMATCH"));
    }
}
