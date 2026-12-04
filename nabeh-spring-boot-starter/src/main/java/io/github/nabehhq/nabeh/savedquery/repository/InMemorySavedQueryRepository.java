package io.github.nabehhq.nabeh.savedquery.repository;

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

import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SavedQuery;

/**
 * In-memory saved-query repository. Development default; loses favorites on restart (the startup guard logs the
 * memory-store warning rather than failing). Schedules fire only inside this process and are lost on restart.
 * <p>
 * Idempotency of the unique index mirrors the report store: a concurrent duplicate on {@code (tenant, actor, hash)}
 * throws {@link SavedQueryConflictException} and the losing row is rolled back. Run writes are row-replacement like
 * {@code transition}, and the terminal write is compare-and-set on {@code last_report_id} so a late run cannot
 * overwrite a newer one.
 */
public class InMemorySavedQueryRepository implements SavedQueryRepository {

    private final Map<String, SavedQueryRecord> records = new ConcurrentHashMap<>();
    // Maps (tenant|actor|hash) to the favorite id, not the record: rows are immutable
    // and replaced on every edit and run write, so pinning the record here would keep
    // the insert snapshot and break value-matched removal after an edit.
    private final Map<String, String> byHash = new ConcurrentHashMap<>();

    @Override
    public void save(SavedQueryRecord record) {
        SavedQuery query = record.query();
        SavedQueryRecord previous = records.putIfAbsent(query.savedQueryId(), record);
        if (previous != null) {
            throw new SavedQueryConflictException(
                    "A saved query with id '" + query.savedQueryId() + "' already exists");
        }
        String winnerId = byHash.putIfAbsent(hashKey(query.tenantId(), query.actorId(), record.sqlHash()),
                query.savedQueryId());
        if (winnerId != null) {
            records.remove(query.savedQueryId(), record);
            throw new SavedQueryConflictException("A saved query with this SQL already exists: " + winnerId);
        }
    }

    @Override
    public Optional<SavedQueryRecord> findInTenant(@Nullable String tenantId, String savedQueryId) {
        SavedQueryRecord record = records.get(savedQueryId);
        if (record == null || !tenantEquals(record.query().tenantId(), tenantId)) {
            return Optional.empty();
        }
        return Optional.of(record);
    }

    @Override
    public Optional<SavedQueryRecord> findById(String savedQueryId) {
        return Optional.ofNullable(records.get(savedQueryId));
    }

    @Override
    public Optional<SavedQueryRecord> findByHash(@Nullable String tenantId, String actorId, String sqlHash) {
        String savedQueryId = byHash.get(hashKey(tenantId, actorId, sqlHash));
        if (savedQueryId == null) {
            return Optional.empty();
        }
        // Resolve through records so the caller sees the current name/SQL/run state,
        // never an insert snapshot pinned in the hash index.
        SavedQueryRecord record = records.get(savedQueryId);
        if (record == null || !tenantEquals(record.query().tenantId(), tenantId)
                || !record.query().actorId().equals(actorId)) {
            return Optional.empty();
        }
        return Optional.of(record);
    }

    @Override
    public List<SavedQueryRecord> listInTenant(@Nullable String tenantId, int limit, @Nullable String cursor,
            @Nullable String q) {
        long effectiveLimit = Math.max(1, Math.min(limit, 100));
        SavedQueryRepository.Cursor decoded = SavedQueryRepository.decodeCursor(cursor);
        String needle = normalizeQuery(q);
        List<SavedQueryRecord> page = new ArrayList<>();
        for (SavedQueryRecord r : records.values()) {
            if (!tenantEquals(r.query().tenantId(), tenantId)) {
                continue;
            }
            if (needle != null && !matchesQuery(r.query(), needle)) {
                continue;
            }
            if (decoded != null) {
                int byTime = r.query().lastUsedAt().compareTo(decoded.lastUsedAt());
                if (byTime > 0 || (byTime == 0 && r.query().savedQueryId().compareTo(decoded.savedQueryId()) >= 0)) {
                    continue;
                }
            }
            page.add(r);
        }
        page.sort(Comparator.comparing((SavedQueryRecord r) -> r.query().lastUsedAt()).reversed()
                .thenComparing(r -> r.query().savedQueryId(), Comparator.reverseOrder()));
        if (page.size() > effectiveLimit) {
            return new ArrayList<>(page.subList(0, (int) effectiveLimit));
        }
        return page;
    }

    @Override
    public List<SavedQueryRecord> listAllInTenant(@Nullable String tenantId, Filter filter) {
        String needle = normalizeQuery(filter.q());
        List<SavedQueryRecord> matched = new ArrayList<>();
        for (SavedQueryRecord r : records.values()) {
            SavedQuery q = r.query();
            if (!tenantEquals(q.tenantId(), tenantId)) {
                continue;
            }
            if (!matchesFilter(q, filter, needle)) {
                continue;
            }
            matched.add(r);
        }
        matched.sort(Comparator.comparing((SavedQueryRecord r) -> r.query().lastUsedAt()).reversed()
                .thenComparing(r -> r.query().savedQueryId(), Comparator.reverseOrder()));
        return matched;
    }

    @Override
    public List<String> distinctCreatorsInTenant(@Nullable String tenantId) {
        return records.values().stream().map(SavedQueryRecord::query).filter(q -> tenantEquals(q.tenantId(), tenantId))
                .map(SavedQuery::actorId).distinct().sorted().toList();
    }

    @Override
    public int countAttentionInTenant(@Nullable String tenantId) {
        int count = 0;
        for (SavedQueryRecord r : records.values()) {
            SavedQuery q = r.query();
            if (tenantEquals(q.tenantId(), tenantId) && q.needsAttention()) {
                count++;
            }
        }
        return count;
    }

    @Override
    public void update(SavedQueryRecord record, boolean clearRunState) {
        SavedQuery target = record.query();
        records.computeIfPresent(target.savedQueryId(), (id, existing) -> {
            SavedQuery current = existing.query();
            if (!tenantEquals(current.tenantId(), target.tenantId()) || !current.actorId().equals(target.actorId())) {
                // The service gates edits on the creator; keep the row untouched rather
                // than let a mismatched record rewrite someone else's favorite.
                return existing;
            }
            String oldKey = hashKey(current.tenantId(), current.actorId(), existing.sqlHash());
            String newKey = hashKey(current.tenantId(), current.actorId(), record.sqlHash());
            if (!oldKey.equals(newKey)) {
                String winnerId = byHash.putIfAbsent(newKey, id);
                if (winnerId != null) {
                    // Thrown before any mutation: computeIfPresent leaves the mapping
                    // unchanged when the function throws.
                    throw new SavedQueryConflictException("A saved query with this SQL already exists: " + winnerId);
                }
                byHash.remove(oldKey, id);
            }
            return new SavedQueryRecord(new SavedQuery(id, current.tenantId(), current.actorId(), target.name(),
                    target.sql(), target.format(), current.createdAt(), target.updatedAt(), current.lastUsedAt(),
                    clearRunState ? null : current.lastRunAt(), clearRunState ? null : current.lastReportId(),
                    clearRunState ? null : current.lastRunBy(), clearRunState ? null : current.lastRunStatus(),
                    clearRunState ? null : current.lastErrorCode(), clearRunState ? null : current.lastErrorMessage(),
                    false), record.sqlHash());
        });
    }

    @Override
    public void recordRunQueued(String savedQueryId, String reportId, String actorId, Instant at) {
        records.computeIfPresent(savedQueryId, (id, existing) -> {
            SavedQuery q = existing.query();
            return new SavedQueryRecord(copyRun(q, at, at, reportId, actorId, ReportStatus.QUEUED, null, null),
                    existing.sqlHash());
        });
    }

    @Override
    public boolean updateLastRun(String savedQueryId, String expectedReportId, ReportStatus status,
            @Nullable String errorCode, @Nullable String errorMessage) {
        AtomicBoolean applied = new AtomicBoolean(false);
        records.computeIfPresent(savedQueryId, (id, existing) -> {
            SavedQuery q = existing.query();
            if (!expectedReportId.equals(q.lastReportId())) {
                // A newer admission replaced the link; this run lost and must not write.
                return existing;
            }
            applied.set(true);
            return new SavedQueryRecord(copyRun(q, q.lastUsedAt(), q.lastRunAt(), q.lastReportId(), q.lastRunBy(),
                    status, errorCode, errorMessage), existing.sqlHash());
        });
        return applied.get();
    }

    @Override
    public void recordRunRejected(String savedQueryId, String actorId, Instant at, String errorCode,
            String errorMessage) {
        records.computeIfPresent(savedQueryId, (id, existing) -> {
            SavedQuery q = existing.query();
            return new SavedQueryRecord(copyRun(q, at, at, null, actorId, ReportStatus.FAILED, errorCode, errorMessage),
                    existing.sqlHash());
        });
    }

    @Override
    public int markStaleRunsFailed(Instant now) {
        int count = 0;
        for (Map.Entry<String, SavedQueryRecord> entry : records.entrySet()) {
            SavedQueryRecord existing = entry.getValue();
            SavedQuery q = existing.query();
            if (q.lastRunStatus() != ReportStatus.QUEUED && q.lastRunStatus() != ReportStatus.GENERATING) {
                continue;
            }
            // Timestamps keep their admission semantics: the attempt was admitted at
            // last_run_at and merely discovered stale at `now` (matching the report
            // rows, which also only flip status + error).
            SavedQueryRecord failed = new SavedQueryRecord(
                    copyRun(q, q.lastUsedAt(), q.lastRunAt(), q.lastReportId(), q.lastRunBy(), ReportStatus.FAILED,
                            "WORKER_RESTARTED", "Report worker restarted; job was interrupted"),
                    existing.sqlHash());
            if (records.replace(entry.getKey(), existing, failed)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public List<SavedQueryRecord> findWithLastReport() {
        List<SavedQueryRecord> linked = new ArrayList<>();
        for (SavedQueryRecord record : records.values()) {
            if (record.query().lastReportId() != null) {
                linked.add(record);
            }
        }
        return linked;
    }

    @Override
    public void clearLastReport(String savedQueryId) {
        records.computeIfPresent(savedQueryId, (id, existing) -> {
            SavedQuery q = existing.query();
            if (q.lastReportId() == null) {
                return existing;
            }
            return new SavedQueryRecord(copyRun(q, q.lastUsedAt(), q.lastRunAt(), null, q.lastRunBy(),
                    q.lastRunStatus(), q.lastErrorCode(), q.lastErrorMessage()), existing.sqlHash());
        });
    }

    @Override
    public boolean delete(@Nullable String tenantId, String actorId, String savedQueryId) {
        SavedQueryRecord removed = records.get(savedQueryId);
        if (removed == null || !tenantEquals(removed.query().tenantId(), tenantId)
                || !removed.query().actorId().equals(actorId)) {
            return false;
        }
        // Value-matched remove so a concurrent edit/delete cannot double-fire the
        // hash-index cleanup below.
        if (!records.remove(savedQueryId, removed)) {
            return false;
        }
        byHash.remove(hashKey(removed.query().tenantId(), removed.query().actorId(), removed.sqlHash()), savedQueryId);
        return true;
    }

    private static SavedQuery copyRun(SavedQuery q, Instant lastUsedAt, @Nullable Instant lastRunAt,
            @Nullable String lastReportId, @Nullable String lastRunBy, @Nullable ReportStatus status,
            @Nullable String errorCode, @Nullable String errorMessage) {
        return new SavedQuery(q.savedQueryId(), q.tenantId(), q.actorId(), q.name(), q.sql(), q.format(), q.createdAt(),
                q.updatedAt(), lastUsedAt, lastRunAt, lastReportId, lastRunBy, status, errorCode, errorMessage, false);
    }

    private static boolean matchesQuery(SavedQuery query, String needle) {
        return query.name().toLowerCase(Locale.ROOT).contains(needle)
                || query.actorId().toLowerCase(Locale.ROOT).contains(needle);
    }

    private static boolean matchesFilter(SavedQuery q, Filter f, @Nullable String needle) {
        if (needle != null && !matchesQuery(q, needle)) {
            return false;
        }
        if (!inRange(q.createdAt(), f.createdFrom(), f.createdTo())
                || !inRange(q.updatedAt(), f.updatedFrom(), f.updatedTo())
                || !inRange(q.lastRunAt(), f.lastRunFrom(), f.lastRunTo())) {
            return false;
        }
        if (f.format() != null && q.format() != f.format()) {
            return false;
        }
        if (!matchesActor(q.actorId(), f)) {
            return false;
        }
        if (f.needsAttentionOnly() && !q.needsAttention()) {
            return false;
        }
        return matchesRunStatus(q, f.lastRunStatus());
    }

    private static boolean inRange(@Nullable Instant value, @Nullable Instant from, @Nullable Instant to) {
        if (from != null && (value == null || value.isBefore(from))) {
            return false;
        }
        return to == null || (value != null && !value.isAfter(to));
    }

    private static boolean matchesActor(String actorId, Filter f) {
        if (hasText(f.creator()) && !actorId.equalsIgnoreCase(f.creator().trim())) {
            return false;
        }
        if (hasText(f.mineActorId()) && !actorId.equals(f.mineActorId())) {
            return false;
        }
        return !hasText(f.excludeActorId()) || !actorId.equals(f.excludeActorId());
    }

    private static boolean matchesRunStatus(SavedQuery q, @Nullable RunStatusFilter lastRunStatus) {
        return switch (lastRunStatus) {
            case null -> true;
            case RunStatusFilter.Attention() -> q.needsAttention();
            case RunStatusFilter.Never() -> q.lastRunStatus() == null;
            case RunStatusFilter.Status(var status) -> q.lastRunStatus() == status;
        };
    }

    private static boolean hasText(@Nullable String value) {
        return value != null && !value.isBlank();
    }

    private static @Nullable String normalizeQuery(@Nullable String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        return q.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean tenantEquals(@Nullable String stored, @Nullable String queried) {
        String left = stored == null ? "" : stored;
        String right = queried == null ? "" : queried;
        return left.equals(right);
    }

    private static String hashKey(@Nullable String tenantId, String actorId, String sqlHash) {
        return (tenantId == null ? "" : tenantId) + "|" + actorId + "|" + sqlHash;
    }

    public int size() {
        return records.size();
    }

    public void clear() {
        records.clear();
        byHash.clear();
    }
}
