package io.github.nabehhq.nabeh.report.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;

/**
 * Repository for report metadata. All owner-facing queries filter tenant + actor. Transitions use compare-and-set so a
 * cancelled/deleted job cannot be resurrected.
 */
public interface ReportMetadataRepository {

    record Cursor(Instant createdAt, String reportId) {
    }

    /**
     * Sealed status filter covering computed buckets ({@code ACTIVE}, {@code READY}, {@code EXPIRED}) and exact
     * statuses.
     */
    sealed interface StatusFilter
            permits StatusFilter.Active, StatusFilter.Ready, StatusFilter.Expired, StatusFilter.Exact {
        record Active() implements StatusFilter {
        }

        record Ready() implements StatusFilter {
        }

        record Expired() implements StatusFilter {
        }

        record Exact(ReportStatus status) implements StatusFilter {
            public Exact {
                Objects.requireNonNull(status, "status must not be null");
            }
        }
    }

    /** Expiry-window filter for report listings. */
    enum ExpiryFilter {
        ACTIVE, SOON, EXPIRED
    }

    /** Supported server-side sort orders for report listings. */
    enum SortOrder {
        CREATED_DESC, CREATED_ASC, UPDATED_DESC, UPDATED_ASC, BYTE_SIZE_DESC, BYTE_SIZE_ASC, ROW_COUNT_DESC,
        ROW_COUNT_ASC, EXPIRES_ASC, EXPIRES_DESC
    }

    /** Optional server-side filter, sort, and page parameters for owner report queries. */
    record Query(int page, int size, @Nullable String cursor, @Nullable String q, @Nullable String savedQueryId,
            @Nullable Instant createdFrom, @Nullable Instant createdTo, @Nullable StatusFilter status,
            @Nullable ReportOrigin origin, @Nullable ReportFormat format, @Nullable ExpiryFilter expiry,
            @Nullable Long minRows, @Nullable Long maxRows, @Nullable Long minBytes, @Nullable Long maxBytes,
            @Nullable SortOrder sort) {
    }

    /** Lifecycle KPI summary computed across non-deleted owned reports (optionally scoped to one saved query). */
    record Summary(int totalCount, int activeCount, int readyCount, long readyBytes, int expiringSoonCount,
            int failedCount) {
        public static Summary empty() {
            return new Summary(0, 0, 0, 0L, 0, 0);
        }
    }

    /** Paged, filtered, sorted report result together with summary counts. */
    record Page(List<ReportRecord> items, @Nullable String nextCursor, int page, int size, int total, int totalPages,
            Summary summary) {
    }

    static Cursor decodeCursor(@Nullable String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        int separator = cursor.lastIndexOf('|');
        if (separator <= 0 || separator == cursor.length() - 1) {
            throw new IllegalArgumentException("Invalid report cursor");
        }
        try {
            return new Cursor(Instant.parse(cursor.substring(0, separator)), cursor.substring(separator + 1));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid report cursor", e);
        }
    }

    void save(ReportRecord record);

    Optional<ReportRecord> findOwned(String tenantId, String actorId, String reportId);

    /**
     * Ownership-bypassing lookup used internally by the report worker to re-fetch its own row after claiming it.
     */
    Optional<ReportRecord> findById(String reportId);

    Optional<ReportRecord> findByIdempotencyKey(String tenantId, String actorId, String key);

    /**
     * Atomic status transition. Returns false if the current status does not match {@code from} (e.g. the job was
     * cancelled or deleted concurrently).
     */
    boolean transition(String reportId, ReportStatus from, ReportStatus to, @Nullable String errorCode,
            @Nullable String errorMessage);

    /**
     * Progress update; only applies while status is {@code GENERATING}.
     */
    void updateProgress(String reportId, ReportStage stage, long rowCount, long byteSize, long estimatedScanRows);

    List<ReportRecord> listOwned(String tenantId, String actorId, int limit, @Nullable String cursor);

    Page queryOwned(String tenantId, String actorId, Query query, Instant now);

    int countActive(String tenantId, String actorId);

    /**
     * Scheduled runs of one favorite that are still {@code QUEUED} or {@code GENERATING}. Manual runs
     * ({@code origin = SAVED}) do not count.
     */
    /** Active SCHEDULE reports whose idempotency key belongs to this schedule. */
    int countActiveScheduled(String tenantId, String actorId, String scheduleId);

    /**
     * Marks in-progress rows failed when their heartbeat is missing or at or before {@code now - grace}. A newer
     * heartbeat belongs to a live worker.
     */
    int failOrphans(Instant now, Duration grace);

    /**
     * Fails rows with no heartbeat, using a 60s grace for any heartbeat that is set.
     */
    default int failOrphans(Instant now) {
        return failOrphans(now, Duration.ofSeconds(60));
    }

    /** Refreshes {@code heartbeat_at} for this worker's in-progress rows. */
    int heartbeat(String workerId, Instant now);

    /** In-progress rows whose heartbeat is missing or older than the grace period. */
    List<ReportRecord> findQuiet(Instant now, Duration grace);

    /**
     * Claims one quiet row for a new run: status returns to {@code QUEUED}, attempts increments, and the heartbeat
     * belongs to {@code workerId}. Returns false when another worker won the row or the heartbeat is no longer quiet.
     */
    boolean claimForRecovery(String reportId, int expectedAttempts, String workerId, Instant now, Duration grace);

    /**
     * Fails one quiet row that has already used its recovery attempts. Returns false when the row is no longer the
     * expected quiet attempt.
     */
    boolean failQuiet(String reportId, int expectedAttempts, Instant now, Duration grace);

    /**
     * Drops the heartbeat on a recovery claim whose worker could not be submitted, so the next sweep can claim it
     * again.
     */
    void abandonRecovery(String reportId, String workerId);

    List<ReportRecord> findExpired(Instant now);

    void purge(String reportId);
}
