package io.github.nabehhq.nabeh.report.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportMetadata;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;

/**
 * In-memory report metadata repository. Development default; loses history on restart.
 * <p>
 * Idempotency inserts are atomic: a concurrent duplicate key throws {@link ReportIdempotencyConflictException} and the
 * losing row is rolled back.
 */
public class InMemoryReportMetadataRepository implements ReportMetadataRepository {

    private final Map<String, ReportRecord> records = new ConcurrentHashMap<>();
    // Maps the key to the report id, not the record: records are immutable and are
    // replaced on every transition, so holding the record here would pin the initial
    // QUEUED snapshot and break purge's value-matched remove.
    private final Map<String, String> byIdempotency = new ConcurrentHashMap<>();

    @Override
    public void save(ReportRecord record) {
        ReportRecord previous = records.putIfAbsent(record.reportId(), record);
        if (previous != null) {
            throw new ReportIdempotencyConflictException("A report with id '" + record.reportId() + "' already exists");
        }
        if (hasKey(record)) {
            String key = idemKey(record.tenantId(), record.actorId(), record.idempotencyKey());
            String winnerId = byIdempotency.putIfAbsent(key, record.reportId());
            if (winnerId != null) {
                records.remove(record.reportId(), record);
                throw new ReportIdempotencyConflictException(
                        "A report with this idempotency key already exists: " + winnerId);
            }
        }
    }

    @Override
    public Optional<ReportRecord> findOwned(String tenantId, String actorId, String reportId) {
        ReportRecord record = records.get(reportId);
        if (record == null || !ownerEquals(record, tenantId, actorId)) {
            return Optional.empty();
        }
        return Optional.of(record);
    }

    @Override
    public Optional<ReportRecord> findById(String reportId) {
        return Optional.ofNullable(records.get(reportId));
    }

    @Override
    public Optional<ReportRecord> findByIdempotencyKey(String tenantId, String actorId, String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        String reportId = byIdempotency.get(idemKey(tenantId, actorId, key));
        if (reportId == null) {
            return Optional.empty();
        }
        // Resolve through records so the caller sees the current status/progress,
        // never the QUEUED snapshot captured at insert time.
        ReportRecord record = records.get(reportId);
        if (record == null || !ownerEquals(record, tenantId, actorId)) {
            return Optional.empty();
        }
        return Optional.of(record);
    }

    @Override
    public boolean transition(String reportId, ReportStatus from, ReportStatus to, @Nullable String errorCode,
            @Nullable String errorMessage) {
        AtomicBoolean applied = new AtomicBoolean(false);
        records.computeIfPresent(reportId, (id, existing) -> {
            if (existing.status() != from) {
                return existing;
            }
            ReportMetadata m = existing.metadata();
            applied.set(true);
            return existing.withMetadata(new ReportMetadata(m.reportId(), m.tenantId(), m.actorId(), m.question(),
                    m.format(), to, m.stage(), m.rowCount(), m.byteSize(), m.estimatedScanRows(), m.createdAt(),
                    Instant.now(), m.expiresAt(), errorCode, errorMessage, m.savedQueryId(), m.origin()));
        });
        return applied.get();
    }

    @Override
    public void updateProgress(String reportId, ReportStage stage, long rowCount, long byteSize,
            long estimatedScanRows) {
        records.computeIfPresent(reportId, (id, existing) -> {
            if (existing.status() != ReportStatus.GENERATING) {
                return existing;
            }
            ReportMetadata m = existing.metadata();
            return existing.withMetadata(new ReportMetadata(m.reportId(), m.tenantId(), m.actorId(), m.question(),
                    m.format(), m.status(), stage, rowCount, byteSize, estimatedScanRows, m.createdAt(), Instant.now(),
                    m.expiresAt(), m.errorCode(), m.errorMessage(), m.savedQueryId(), m.origin()));
        });
    }

    @Override
    public List<ReportRecord> listOwned(String tenantId, String actorId, int limit, @Nullable String cursor) {
        long effectiveLimit = Math.max(1, Math.min(limit, 100));
        ReportMetadataRepository.Cursor decoded = ReportMetadataRepository.decodeCursor(cursor);
        List<ReportRecord> owned = new ArrayList<>();
        for (ReportRecord r : records.values()) {
            if (!ownerEquals(r, tenantId, actorId) || r.status() == ReportStatus.DELETED) {
                continue;
            }
            if (decoded != null) {
                int byTime = r.createdAt().compareTo(decoded.createdAt());
                if (byTime > 0 || (byTime == 0 && r.reportId().compareTo(decoded.reportId()) >= 0)) {
                    continue;
                }
            }
            owned.add(r);
        }
        owned.sort(Comparator.comparing(ReportRecord::createdAt).reversed().thenComparing(ReportRecord::reportId,
                Comparator.reverseOrder()));
        if (owned.size() > effectiveLimit) {
            return new ArrayList<>(owned.subList(0, (int) effectiveLimit));
        }
        return owned;
    }

    @Override
    public Page queryOwned(String tenantId, String actorId, Query query, Instant now) {
        int effectiveSize = query.size() <= 0 ? 20 : Math.min(Math.max(query.size(), 1), 100);
        int pageIndex = Math.max(query.page(), 0);
        ReportMetadataRepository.Cursor decoded = ReportMetadataRepository.decodeCursor(query.cursor());

        Instant soonCutoff = now.plusSeconds(86_400);
        @Nullable
        String scopedSavedQueryId = query.savedQueryId() != null && !query.savedQueryId().isBlank()
                ? query.savedQueryId().trim()
                : null;
        @Nullable
        String needle = query.q() != null && !query.q().isBlank() ? query.q().trim().toLowerCase(Locale.ROOT) : null;

        int totalSummaryCount = 0;
        int activeCount = 0;
        int readyCount = 0;
        long readyBytes = 0L;
        int soonCount = 0;
        int failedCount = 0;

        List<ReportRecord> matched = new ArrayList<>();
        for (ReportRecord r : records.values()) {
            if (!ownerEquals(r, tenantId, actorId) || r.status() == ReportStatus.DELETED) {
                continue;
            }
            if (scopedSavedQueryId != null && !scopedSavedQueryId.equals(r.savedQueryId())) {
                continue;
            }

            totalSummaryCount++;
            boolean active = r.status() == ReportStatus.QUEUED || r.status() == ReportStatus.GENERATING;
            boolean notExpired = r.expiresAt() != null && r.expiresAt().isAfter(now);
            boolean readyNotExpired = r.status() == ReportStatus.READY && notExpired;
            if (active) {
                activeCount++;
            }
            if (readyNotExpired) {
                readyCount++;
                readyBytes += r.byteSize();
                if (!r.expiresAt().isAfter(soonCutoff)) {
                    soonCount++;
                }
            }
            if (r.status() == ReportStatus.FAILED) {
                failedCount++;
            }

            if (matchesReportFilter(r, query, needle, now, soonCutoff)) {
                matched.add(r);
            }
        }

        Summary summary = new Summary(totalSummaryCount, activeCount, readyCount, readyBytes, soonCount, failedCount);
        // Cursor pagination is keyed on (createdAt DESC, reportId DESC).
        matched.sort(decoded != null ? comparatorFor(SortOrder.CREATED_DESC) : comparatorFor(query.sort()));

        int total = matched.size();
        List<ReportRecord> items;
        @Nullable
        String nextCursor = null;

        if (decoded != null) {
            List<ReportRecord> afterCursor = new ArrayList<>(effectiveSize + 1);
            for (ReportRecord r : matched) {
                int byTime = r.createdAt().compareTo(decoded.createdAt());
                if (byTime > 0 || (byTime == 0 && r.reportId().compareTo(decoded.reportId()) >= 0)) {
                    continue;
                }
                afterCursor.add(r);
                if (afterCursor.size() > effectiveSize) {
                    break;
                }
            }
            if (afterCursor.size() > effectiveSize) {
                items = List.copyOf(afterCursor.subList(0, effectiveSize));
                ReportRecord last = items.get(items.size() - 1);
                nextCursor = last.createdAt() + "|" + last.reportId();
            } else {
                items = List.copyOf(afterCursor);
            }
        } else {
            int from = (int) Math.min((long) pageIndex * effectiveSize, total);
            int to = Math.min(from + effectiveSize, total);
            items = List.copyOf(matched.subList(from, to));
            boolean defaultCursorOrder = query.sort() == null || query.sort() == SortOrder.CREATED_DESC;
            if (defaultCursorOrder && to < total && !items.isEmpty()) {
                ReportRecord last = items.get(items.size() - 1);
                nextCursor = last.createdAt() + "|" + last.reportId();
            }
        }

        int totalPages = total == 0 ? 0 : (total + effectiveSize - 1) / effectiveSize;
        return new Page(items, nextCursor, pageIndex, effectiveSize, total, totalPages, summary);
    }

    private static boolean matchesReportFilter(ReportRecord r, Query q, @Nullable String needle, Instant now,
            Instant soonCutoff) {
        if (needle != null && !matchesReportQuery(r, needle)) {
            return false;
        }
        if (!inRange(r.createdAt(), q.createdFrom(), q.createdTo())) {
            return false;
        }
        boolean expired = r.expiresAt() != null && !r.expiresAt().isAfter(now);
        if (!matchesStatus(r, q.status(), expired) || !matchesOrigin(r, q.origin())) {
            return false;
        }
        if (q.format() != null && r.metadata().format() != q.format()) {
            return false;
        }
        if (!matchesExpiry(r, q.expiry(), expired, soonCutoff)) {
            return false;
        }
        return inLongRange(r.rowCount(), q.minRows(), q.maxRows())
                && inLongRange(r.byteSize(), q.minBytes(), q.maxBytes());
    }

    private static boolean inRange(Instant value, @Nullable Instant from, @Nullable Instant to) {
        if (from != null && value.isBefore(from)) {
            return false;
        }
        return to == null || !value.isAfter(to);
    }

    private static boolean inLongRange(long value, @Nullable Long min, @Nullable Long max) {
        if (min != null && value < min) {
            return false;
        }
        return max == null || value <= max;
    }

    private static boolean matchesStatus(ReportRecord r, @Nullable StatusFilter status, boolean expired) {
        return switch (status) {
            case null -> true;
            case StatusFilter.Active() -> r.status() == ReportStatus.QUEUED || r.status() == ReportStatus.GENERATING;
            case StatusFilter.Ready() -> r.status() == ReportStatus.READY && !expired;
            case StatusFilter.Expired() -> r.status() == ReportStatus.READY && expired;
            case StatusFilter.Exact(var expected) -> r.status() == expected;
        };
    }

    private static boolean matchesOrigin(ReportRecord r, @Nullable ReportOrigin origin) {
        if (origin == null) {
            return true;
        }
        ReportOrigin effectiveOrigin = r.metadata().origin() == null ? ReportOrigin.QUESTION : r.metadata().origin();
        return effectiveOrigin == origin;
    }

    private static boolean matchesExpiry(ReportRecord r, @Nullable ExpiryFilter expiry, boolean expired,
            Instant soonCutoff) {
        return switch (expiry) {
            case null -> true;
            case ACTIVE -> r.expiresAt() != null && !expired;
            case SOON -> r.status() == ReportStatus.READY && r.expiresAt() != null && !expired
                    && !r.expiresAt().isAfter(soonCutoff);
            case EXPIRED -> expired;
        };
    }

    private static boolean matchesReportQuery(ReportRecord r, String needle) {
        if (r.question().toLowerCase(Locale.ROOT).contains(needle)
                || r.reportId().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        if (r.errorCode() != null && r.errorCode().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        return r.errorMessage() != null && r.errorMessage().toLowerCase(Locale.ROOT).contains(needle);
    }

    private static Comparator<ReportRecord> comparatorFor(@Nullable SortOrder sort) {
        SortOrder effective = sort == null ? SortOrder.CREATED_DESC : sort;
        return switch (effective) {
            case CREATED_DESC -> Comparator.comparing(ReportRecord::createdAt).reversed()
                    .thenComparing(ReportRecord::reportId, Comparator.reverseOrder());
            case CREATED_ASC -> Comparator.comparing(ReportRecord::createdAt).thenComparing(ReportRecord::reportId);
            case UPDATED_DESC -> Comparator.comparing(ReportRecord::updatedAt).reversed()
                    .thenComparing(ReportRecord::reportId, Comparator.reverseOrder());
            case UPDATED_ASC -> Comparator.comparing(ReportRecord::updatedAt).thenComparing(ReportRecord::reportId);
            case BYTE_SIZE_DESC -> Comparator.comparingLong(ReportRecord::byteSize).reversed()
                    .thenComparing(ReportRecord::createdAt, Comparator.reverseOrder())
                    .thenComparing(ReportRecord::reportId, Comparator.reverseOrder());
            case BYTE_SIZE_ASC -> Comparator.comparingLong(ReportRecord::byteSize)
                    .thenComparing(ReportRecord::createdAt, Comparator.reverseOrder())
                    .thenComparing(ReportRecord::reportId, Comparator.reverseOrder());
            case ROW_COUNT_DESC -> Comparator.comparingLong(ReportRecord::rowCount).reversed()
                    .thenComparing(ReportRecord::createdAt, Comparator.reverseOrder())
                    .thenComparing(ReportRecord::reportId, Comparator.reverseOrder());
            case ROW_COUNT_ASC -> Comparator.comparingLong(ReportRecord::rowCount)
                    .thenComparing(ReportRecord::createdAt, Comparator.reverseOrder())
                    .thenComparing(ReportRecord::reportId, Comparator.reverseOrder());
            case EXPIRES_ASC ->
                    Comparator.comparing(ReportRecord::expiresAt, Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(ReportRecord::reportId);
            case EXPIRES_DESC ->
                    Comparator.comparing(ReportRecord::expiresAt, Comparator.nullsLast(Comparator.reverseOrder()))
                            .thenComparing(ReportRecord::reportId, Comparator.reverseOrder());
        };
    }

    @Override
    public int countActive(String tenantId, String actorId) {
        int count = 0;
        for (ReportRecord r : records.values()) {
            if (ownerEquals(r, tenantId, actorId)
                    && (r.status() == ReportStatus.QUEUED || r.status() == ReportStatus.GENERATING)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public int countActiveScheduled(String tenantId, String actorId, String scheduleId) {
        String prefix = "sched:" + scheduleId + ":";
        int count = 0;
        for (ReportRecord r : records.values()) {
            if (ownerEquals(r, tenantId, actorId) && r.idempotencyKey() != null && r.idempotencyKey().startsWith(prefix)
                    && r.metadata().origin() == ReportOrigin.SCHEDULE
                    && (r.status() == ReportStatus.QUEUED || r.status() == ReportStatus.GENERATING)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public int failOrphans(Instant now, Duration grace) {
        Instant cutoff = now.minus(grace);
        int count = 0;
        for (ReportRecord r : records.values()) {
            if (r.status() != ReportStatus.QUEUED && r.status() != ReportStatus.GENERATING) {
                continue;
            }
            if (r.heartbeatAt() != null && r.heartbeatAt().isAfter(cutoff)) {
                continue;
            }
            ReportMetadata m = r.metadata();
            ReportRecord failed = r.withMetadata(new ReportMetadata(m.reportId(), m.tenantId(), m.actorId(),
                    m.question(), m.format(), ReportStatus.FAILED, ReportStage.QUEUED, m.rowCount(), m.byteSize(),
                    m.estimatedScanRows(), m.createdAt(), now, m.expiresAt(), "WORKER_RESTARTED",
                    "Report worker restarted; job was interrupted", m.savedQueryId(), m.origin()));
            if (records.replace(r.reportId(), r, failed)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public int heartbeat(String workerId, Instant now) {
        if (workerId == null || workerId.isBlank()) {
            return 0;
        }
        int count = 0;
        for (ReportRecord r : records.values()) {
            if (!workerId.equals(r.workerId())) {
                continue;
            }
            if (r.status() != ReportStatus.QUEUED && r.status() != ReportStatus.GENERATING) {
                continue;
            }
            if (records.replace(r.reportId(), r, r.withLease(workerId, now))) {
                count++;
            }
        }
        return count;
    }

    @Override
    public List<ReportRecord> findQuiet(Instant now, Duration grace) {
        Instant cutoff = now.minus(grace);
        List<ReportRecord> quiet = new ArrayList<>();
        for (ReportRecord r : records.values()) {
            if (r.status() != ReportStatus.QUEUED && r.status() != ReportStatus.GENERATING) {
                continue;
            }
            if (r.heartbeatAt() != null && r.heartbeatAt().isAfter(cutoff)) {
                continue;
            }
            quiet.add(r);
        }
        quiet.sort(Comparator.comparing((ReportRecord r) -> r.heartbeatAt() == null ? Instant.EPOCH : r.heartbeatAt())
                .thenComparing(ReportRecord::reportId));
        return List.copyOf(quiet);
    }

    @Override
    public boolean claimForRecovery(String reportId, int expectedAttempts, String workerId, Instant now,
            Duration grace) {
        Instant cutoff = now.minus(grace);
        while (true) {
            ReportRecord current = records.get(reportId);
            if (!quietAt(current, expectedAttempts, cutoff)) {
                return false;
            }
            ReportMetadata m = current.metadata();
            ReportRecord claimed = new ReportRecord(
                    new ReportMetadata(m.reportId(), m.tenantId(), m.actorId(), m.question(), m.format(),
                            ReportStatus.QUEUED, ReportStage.QUEUED, 0, 0, m.estimatedScanRows(), m.createdAt(), now,
                            m.expiresAt(), null, null, m.savedQueryId(), m.origin()),
                    current.storageKey(), current.idempotencyKey(), current.timezone(), current.conversationId(),
                    current.sql(), workerId, now, expectedAttempts + 1);
            if (records.replace(reportId, current, claimed)) {
                return true;
            }
        }
    }

    @Override
    public boolean failQuiet(String reportId, int expectedAttempts, Instant now, Duration grace) {
        Instant cutoff = now.minus(grace);
        while (true) {
            ReportRecord current = records.get(reportId);
            if (!quietAt(current, expectedAttempts, cutoff)) {
                return false;
            }
            ReportMetadata m = current.metadata();
            ReportRecord failed = current.withMetadata(new ReportMetadata(m.reportId(), m.tenantId(), m.actorId(),
                    m.question(), m.format(), ReportStatus.FAILED, ReportStage.QUEUED, m.rowCount(), m.byteSize(),
                    m.estimatedScanRows(), m.createdAt(), now, m.expiresAt(), "WORKER_RESTARTED",
                    "Report worker restarted; job was interrupted", m.savedQueryId(), m.origin()));
            if (records.replace(reportId, current, failed)) {
                return true;
            }
        }
    }

    @Override
    public void abandonRecovery(String reportId, String workerId) {
        ReportRecord current = records.get(reportId);
        if (current == null || current.status() != ReportStatus.QUEUED || !workerId.equals(current.workerId())) {
            return;
        }
        records.replace(reportId, current, current.withLease(workerId, null));
    }

    private static boolean quietAt(ReportRecord current, int expectedAttempts, Instant cutoff) {
        if (current == null) {
            return false;
        }
        if (current.status() != ReportStatus.QUEUED && current.status() != ReportStatus.GENERATING) {
            return false;
        }
        if (current.attempts() != expectedAttempts) {
            return false;
        }
        return current.heartbeatAt() == null || !current.heartbeatAt().isAfter(cutoff);
    }

    @Override
    public List<ReportRecord> findExpired(Instant now) {
        List<ReportRecord> expired = new ArrayList<>();
        for (ReportRecord r : records.values()) {
            if (r.status() == ReportStatus.DELETED || (r.expiresAt() != null && !r.expiresAt().isAfter(now))) {
                expired.add(r);
            }
        }
        return expired;
    }

    @Override
    public void purge(String reportId) {
        ReportRecord removed = records.remove(reportId);
        if (hasKey(removed)) {
            // Unconditional remove: the value is the report id, so there is no
            // stale-record equality to miss after a transition.
            byIdempotency.remove(idemKey(removed.tenantId(), removed.actorId(), removed.idempotencyKey()));
        }
    }

    private static boolean hasKey(@Nullable ReportRecord record) {
        return record != null && record.idempotencyKey() != null && !record.idempotencyKey().isBlank();
    }

    private static boolean ownerEquals(ReportRecord r, String tenantId, String actorId) {
        String t = r.tenantId() == null ? "" : r.tenantId();
        return t.equals(tenantId == null ? "" : tenantId) && r.actorId().equals(actorId);
    }

    private static String idemKey(String tenantId, String actorId, String key) {
        return (tenantId == null ? "" : tenantId) + "|" + actorId + "|" + key;
    }

    public int size() {
        return records.size();
    }

    public void clear() {
        records.clear();
        byIdempotency.clear();
    }
}
