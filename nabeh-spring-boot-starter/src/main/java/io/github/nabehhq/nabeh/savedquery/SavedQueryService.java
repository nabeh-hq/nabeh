package io.github.nabehhq.nabeh.savedquery;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.SavedQueryRunTracker;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryConflictException;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRecord;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.SavedQueryRepository.RunStatusFilter;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRepository;
import io.github.nabehhq.nabeh.savedquery.repository.ScheduleRows;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import jakarta.servlet.http.HttpServletRequest;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Select;

/**
 * Saved-query favorites: save, edit, list, run, delete, and last-run tracking (design {@code _designs/saved-queries.md}
 * §6).
 * <p>
 * {@link #run} is the <b>single admission owner</b>: it loads the favorite in the caller's tenant, re-applies the
 * AST-only guard synchronously so a drifted statement fails with {@code 422} instead of a doomed queued job, records
 * the rejection on the favorite, and only then hands a snapshot to {@link ReportGenerationService#admitSavedQuery}. The
 * worker re-validates the snapshot at execution because that is the security boundary.
 * <p>
 * Reads re-apply the guard and cache the verdict per {@code (sql_hash, model_version)}: a statement that now hits
 * {@code COLUMN_DENIED}/{@code STAR_SELECT_DENIED} is returned as {@code sql: null} + {@code sqlRedacted: true} to
 * everyone except the creator, who still needs the text to repair it (§10).
 * <p>
 * The service implements {@link SavedQueryRunTracker}: the report pipeline calls back as runs are admitted and reach
 * terminal states.
 */
public class SavedQueryService implements SavedQueryRunTracker {

    private static final Logger log = LoggerFactory.getLogger(SavedQueryService.class);

    /** Schema-level name bound (§11); no item caps exist by product decision. */
    static final int MAX_NAME_LENGTH = 120;

    /**
     * {@code MEDIUMTEXT} ceiling on MySQL/MariaDB (§6.1). A database guard rail, not a product cap: input above it is
     * rejected before the driver can raise an integrity error.
     */
    static final long MAX_SQL_BYTES = 16L * 1024 * 1024;

    private final SavedQueryRepository repository;
    private final ScheduleRepository schedules;
    private final SqlPlanner planner;
    private final ReportGenerationService reports;
    private final NabehProperties properties;
    private final NabehCallerResolver callerResolver;
    private final String modelVersion;
    private final Map<String, Boolean> redactionVerdicts = new ConcurrentHashMap<>();

    public SavedQueryService(SavedQueryRepository repository, SqlPlanner planner, ReportGenerationService reports,
            NabehProperties properties, NabehCallerResolver callerResolver, SemanticModel semanticModel,
            ScheduleRepository schedules) {
        this.repository = Objects.requireNonNull(repository);
        this.schedules = Objects.requireNonNull(schedules);
        this.planner = Objects.requireNonNull(planner);
        this.reports = Objects.requireNonNull(reports);
        this.properties = Objects.requireNonNull(properties);
        this.callerResolver = Objects.requireNonNull(callerResolver);
        this.modelVersion = modelVersion(Objects.requireNonNull(semanticModel));
    }

    // ---------- Result types ----------

    /** {@code GET /capabilities} payload (§7). */
    public record Capabilities(boolean enabled, boolean canSave, boolean canRun, boolean anonymous, String scope,
            List<String> formats, boolean scheduling, int reportTtlDays) {
    }

    /** {@code GET /} query parameters for filtering, sorting, and paging saved queries. */
    public record ListQuery(int page, int size, @Nullable String cursor, @Nullable String q, @Nullable String id,
            @Nullable Instant createdFrom, @Nullable Instant createdTo, @Nullable Instant updatedFrom,
            @Nullable Instant updatedTo, @Nullable Instant lastRunFrom, @Nullable Instant lastRunTo,
            @Nullable String format, @Nullable String creator, @Nullable Boolean mine, @Nullable Boolean scheduled,
            @Nullable String lastRunStatus, @Nullable Boolean needsAttention, @Nullable Boolean sqlRedacted,
            @Nullable String sort) {
    }

    /** {@code GET /} payload: paged items, cursor compat, total counts, and available facets. */
    public record ListResult(List<SavedQuery> items, @Nullable String nextCursor, int page, int size, int total,
            int totalPages, List<String> creators, int attentionCount, @Nullable Map<String, Integer> scheduleCounts) {
        public ListResult(List<SavedQuery> items, @Nullable String nextCursor) {
            this(items, nextCursor, 0, items.size(), items.size(), items.isEmpty() ? 0 : 1, List.of(), 0, null);
        }

        public ListResult(List<SavedQuery> items, @Nullable String nextCursor, int page, int size, int total,
                int totalPages, List<String> creators, int attentionCount) {
            this(items, nextCursor, page, size, total, totalPages, creators, attentionCount, null);
        }
    }

    /** {@code POST /} result: {@code created=false} means the exact-SQL dedupe hit (200). */
    public record SaveResult(SavedQuery query, boolean created) {
    }

    // ---------- Capabilities ----------

    public Capabilities capabilities(HttpServletRequest servletRequest) {
        CallerScope caller = resolve(servletRequest);
        boolean anonymous = CallerScope.ANONYMOUS.equals(caller);
        ReportGenerationService.Capabilities base = reports.capabilities();
        boolean canRun = base.enabled && (!anonymous || base.anonymousAllowed);
        boolean canSave = base.enabled && !anonymous;
        String tenant = caller.tenantId();
        String scope = tenant == null || tenant.isBlank() ? "deployment" : "tenant";
        boolean scheduling = properties.getReport().getSchedule().isEnabled();
        long days = properties.getReport().getTtl().toDays();
        int reportTtlDays = days < 1 ? 1 : (int) days;
        return new Capabilities(base.enabled, canSave, canRun, anonymous, scope, base.formats, scheduling,
                reportTtlDays);
    }

    // ---------- Reads ----------

    /**
     * Backward-compatible cursor listing delegated to {@link #list(ListQuery, HttpServletRequest)}.
     */
    public ListResult list(int limit, @Nullable String cursor, @Nullable String q, @Nullable String id,
            HttpServletRequest servletRequest) {
        return list(new ListQuery(0, limit, cursor, q, id, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null), servletRequest);
    }

    /**
     * Filterable, sortable, and pageable view of the shared library. A non-blank {@code id} pins the response to that
     * one favorite (the Reports backlink) and is independent of other filters and cursors.
     */
    public ListResult list(ListQuery query, HttpServletRequest servletRequest) {
        CallerScope caller = resolve(servletRequest);
        List<String> creators = repository.distinctCreatorsInTenant(caller.tenantId());
        int attentionCount = repository.countAttentionInTenant(caller.tenantId());

        if (query.id() != null && !query.id().isBlank()) {
            SavedQuery one = readModel(findFor(caller, query.id()), caller);
            return new ListResult(List.of(one), null, 0, 1, 1, 1, creators, attentionCount);
        }

        SavedQueryRepository.Cursor decodedCursor = SavedQueryRepository.decodeCursor(query.cursor());
        ReportFormat formatFilter = parseFilterFormat(query.format());
        RunStatusFilter statusFilter = parseFilterRunStatus(query.lastRunStatus());
        SortSpec sortSpec = parseSort(query.sort());

        int effectiveSize = query.size() <= 0 ? 50 : Math.min(Math.max(query.size(), 1), 100);
        int pageIndex = Math.max(query.page(), 0);

        String mineActorId = Boolean.TRUE.equals(query.mine()) ? caller.actorId() : null;
        String excludeActorId = Boolean.FALSE.equals(query.mine()) ? caller.actorId() : null;

        SavedQueryRepository.Filter filter = new SavedQueryRepository.Filter(query.q(), query.createdFrom(),
                query.createdTo(), query.updatedFrom(), query.updatedTo(), query.lastRunFrom(), query.lastRunTo(),
                formatFilter, query.creator(), mineActorId, excludeActorId, statusFilter,
                Boolean.TRUE.equals(query.needsAttention()));

        List<SavedQueryRecord> candidateRows = repository.listAllInTenant(caller.tenantId(), filter);
        Map<String, Integer> scheduleCounts = scheduleCountsByQuery(caller.tenantId());

        // Defer per-row guard AST redaction checks to the final page unless the caller explicitly filters by
        // sqlRedacted.
        boolean filterByRedacted = query.sqlRedacted() != null;
        List<SavedQueryRecord> matchedRows = new ArrayList<>(candidateRows.size());
        Map<String, SavedQuery> precomputedModels = filterByRedacted ? new HashMap<>() : Map.of();
        for (SavedQueryRecord row : candidateRows) {
            if (query.scheduled() != null) {
                int count = scheduleCounts.getOrDefault(row.query().savedQueryId(), 0);
                if (query.scheduled() != (count > 0)) {
                    continue;
                }
            }
            if (filterByRedacted) {
                SavedQuery model = readModel(row, caller);
                if (model.sqlRedacted() != query.sqlRedacted()) {
                    continue;
                }
                precomputedModels.put(row.query().savedQueryId(), model);
            }
            matchedRows.add(row);
        }

        // Cursor pagination is keyed on (lastUsedAt DESC, savedQueryId DESC).
        SortSpec effectiveSort = decodedCursor != null ? new SortSpec(SortField.LAST_USED_AT, false) : sortSpec;
        Comparator<SavedQuery> itemComparator = comparatorFor(effectiveSort, scheduleCounts);
        matchedRows.sort((a, b) -> itemComparator.compare(a.query(), b.query()));

        int total = matchedRows.size();
        List<SavedQueryRecord> pageRows;
        @Nullable
        String nextCursor = null;

        if (decodedCursor != null) {
            List<SavedQueryRecord> afterCursor = new ArrayList<>(effectiveSize + 1);
            for (SavedQueryRecord row : matchedRows) {
                SavedQuery item = row.query();
                int byTime = item.lastUsedAt().compareTo(decodedCursor.lastUsedAt());
                if (byTime > 0 || (byTime == 0 && item.savedQueryId().compareTo(decodedCursor.savedQueryId()) >= 0)) {
                    continue;
                }
                afterCursor.add(row);
                if (afterCursor.size() > effectiveSize) {
                    break;
                }
            }
            if (afterCursor.size() > effectiveSize) {
                pageRows = afterCursor.subList(0, effectiveSize);
                SavedQuery last = pageRows.get(pageRows.size() - 1).query();
                nextCursor = last.lastUsedAt() + "|" + last.savedQueryId();
            } else {
                pageRows = afterCursor;
            }
        } else {
            int from = (int) Math.min((long) pageIndex * effectiveSize, total);
            int to = Math.min(from + effectiveSize, total);
            pageRows = matchedRows.subList(from, to);
            boolean defaultCursorOrder = effectiveSort.field() == SortField.LAST_USED_AT && !effectiveSort.ascending();
            if (defaultCursorOrder && to < total && !pageRows.isEmpty()) {
                SavedQuery last = pageRows.get(pageRows.size() - 1).query();
                nextCursor = last.lastUsedAt() + "|" + last.savedQueryId();
            }
        }

        List<SavedQuery> window = pageRows.stream().map(row -> {
            SavedQuery precomputed = precomputedModels.get(row.query().savedQueryId());
            return precomputed != null ? precomputed : readModel(row, caller);
        }).toList();

        int totalPages = total == 0 ? 0 : (total + effectiveSize - 1) / effectiveSize;
        return new ListResult(window, nextCursor, pageIndex, effectiveSize, total, totalPages, creators, attentionCount,
                scheduleCounts);
    }

    private Map<String, Integer> scheduleCountsByQuery(@Nullable String tenantId) {
        Map<String, Integer> counts = new HashMap<>();
        for (ScheduleRows.StoredSchedule row : schedules.list(tenantId, null)) {
            counts.merge(row.savedQueryId(), 1, Integer::sum);
        }
        return counts;
    }

    private static @Nullable ReportFormat parseFilterFormat(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ReportFormat.fromId(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new NabehException("INVALID_REQUEST", "Unsupported format filter: " + raw);
        }
    }

    private static @Nullable RunStatusFilter parseFilterRunStatus(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "ATTENTION" -> new RunStatusFilter.Attention();
            case "NEVER" -> new RunStatusFilter.Never();
            case "QUEUED", "GENERATING", "READY", "FAILED", "CANCELLED" ->
                    new RunStatusFilter.Status(ReportStatus.valueOf(upper));
            default -> throw new NabehException("INVALID_REQUEST", "Unsupported lastRunStatus filter: " + raw);
        };
    }

    private enum SortField {
        LAST_USED_AT, CREATED_AT, UPDATED_AT, LAST_RUN_AT, NAME, SCHEDULE_COUNT
    }

    private record SortSpec(SortField field, boolean ascending) {
    }

    private static SortSpec parseSort(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return new SortSpec(SortField.LAST_USED_AT, false);
        }
        String trimmed = raw.trim();
        int colon = trimmed.indexOf(':');
        String fieldRaw = colon >= 0 ? trimmed.substring(0, colon) : trimmed;
        String dir = colon >= 0 ? trimmed.substring(colon + 1) : "desc";
        boolean asc = switch (dir.toLowerCase(Locale.ROOT)) {
            case "asc" -> true;
            case "desc" -> false;
            default -> throw new NabehException("INVALID_REQUEST", "Unsupported sort direction: " + dir);
        };
        SortField field = switch (fieldRaw) {
            case "lastUsedAt" -> SortField.LAST_USED_AT;
            case "createdAt" -> SortField.CREATED_AT;
            case "updatedAt" -> SortField.UPDATED_AT;
            case "lastRunAt" -> SortField.LAST_RUN_AT;
            case "name" -> SortField.NAME;
            case "scheduleCount" -> SortField.SCHEDULE_COUNT;
            default -> throw new NabehException("INVALID_REQUEST", "Unsupported sort field: " + fieldRaw);
        };
        return new SortSpec(field, asc);
    }

    private static Comparator<SavedQuery> comparatorFor(SortSpec spec, Map<String, Integer> scheduleCounts) {
        Comparator<SavedQuery> primary = switch (spec.field()) {
            case LAST_USED_AT -> applyDirection(Comparator.comparing(SavedQuery::lastUsedAt), spec.ascending());
            case CREATED_AT -> applyDirection(Comparator.comparing(SavedQuery::createdAt), spec.ascending());
            case UPDATED_AT -> applyDirection(Comparator.comparing(SavedQuery::updatedAt), spec.ascending());
            case NAME -> applyDirection(Comparator.comparing(q -> q.name().toLowerCase(Locale.ROOT)), spec.ascending());
            case SCHEDULE_COUNT -> applyDirection(
                    Comparator.comparingInt(q -> scheduleCounts.getOrDefault(q.savedQueryId(), 0)), spec.ascending());
            // Keep nulls last regardless of asc/desc.
            case LAST_RUN_AT -> Comparator.comparing(SavedQuery::lastRunAt, Comparator
                    .nullsLast(spec.ascending() ? Comparator.<Instant> naturalOrder() : Comparator.reverseOrder()));
        };
        return primary.thenComparing(SavedQuery::savedQueryId, Comparator.reverseOrder());
    }

    private static <T> Comparator<T> applyDirection(Comparator<T> cmp, boolean ascending) {
        return ascending ? cmp : cmp.reversed();
    }

    /** {@code GET /{id}}: 200 with the caller's redaction applied, or 404. */
    public SavedQuery get(String id, HttpServletRequest servletRequest) {
        CallerScope caller = resolve(servletRequest);
        return readModel(findFor(caller, id), caller);
    }

    // ---------- Save ----------

    /**
     * §6.1: size ceiling → name rules → optional top-level LIMIT strip → guard validation → store the guard-sanitised
     * statement. An exact-SQL duplicate for the same creator returns the existing row with {@code created=false} (the
     * controller answers 200 instead of 201).
     */
    public SaveResult save(@Nullable String name, @Nullable String sql, boolean stripTrailingLimit,
            HttpServletRequest servletRequest) {
        CallerScope caller = resolve(servletRequest);
        if (CallerScope.ANONYMOUS.equals(caller)) {
            throw new NabehException("SAVED_QUERIES_REQUIRE_AUTH", "Saving a query requires an authenticated caller");
        }

        String storedName = normalizeName(name);
        String candidate = prepareSql(sql, stripTrailingLimit);
        SqlPlanner.PlannedSql planned = planner.validate(candidate, QueryMode.REPORT, QueryCancellation.noop());
        String stored = planned.sql();
        String hash = sha256Hex(stored);

        Instant now = Instant.now();
        SavedQuery query = new SavedQuery("sq-" + UUID.randomUUID(), tenantId(caller), caller.actorId(), storedName,
                stored, defaultFormat(), now, now, now, null, null, null, null, null, null, false);

        try {
            repository.save(new SavedQueryRecord(query, hash));
            return new SaveResult(query, true);
        } catch (SavedQueryConflictException duplicate) {
            SavedQueryRecord winner = repository.findByHash(tenantId(caller), caller.actorId(), hash).orElseThrow(
                    () -> new NabehException("INTERNAL", "Duplicate saved query could not be read back", duplicate));
            return new SaveResult(winner.query(), false);
        }
    }

    // ---------- Edit ----------

    /**
     * §6.2: creator only. A SQL change is re-validated, re-hashed, and clears the run state in the same statement (the
     * previous result belongs to the old SQL); rename/format-only edits keep it. A new hash duplicating another
     * favorite of the same creator is {@code 409}, never a silent return of a different row.
     */
    public SavedQuery edit(String id, @Nullable String name, @Nullable String sql, @Nullable String format,
            boolean stripTrailingLimit, HttpServletRequest servletRequest) {
        CallerScope caller = resolve(servletRequest);
        SavedQueryRecord row = findFor(caller, id);
        requireCreator(row, caller);

        boolean stripWithoutSql = stripTrailingLimit && (sql == null || sql.isBlank());
        if (stripWithoutSql) {
            throw new NabehException("INVALID_REQUEST", "stripTrailingLimit is only meaningful when sql is present");
        }

        SavedQuery current = row.query();
        @Nullable
        String newName = name == null ? null : normalizeName(name);
        @Nullable
        ReportFormat newFormat = parseFormat(format);

        @Nullable
        String newSql = null;
        boolean sqlChanged = false;
        if (sql != null) {
            String candidate = prepareSql(sql, stripTrailingLimit);
            SqlPlanner.PlannedSql planned = planner.validate(candidate, QueryMode.REPORT, QueryCancellation.noop());
            newSql = planned.sql();
            sqlChanged = !newSql.equals(current.sql());
        }

        if (newName == null && newFormat == null && newSql == null) {
            return current; // nothing to change
        }

        SavedQuery updated = new SavedQuery(current.savedQueryId(), current.tenantId(), current.actorId(),
                newName != null ? newName : current.name(), newSql != null ? newSql : current.sql(),
                newFormat != null ? newFormat : current.format(), current.createdAt(), Instant.now(),
                current.lastUsedAt(),
                // The previous result belongs to the old SQL (§6.2): clear the run
                // state here exactly as the repository persists it, so the returned
                // card and the stored row agree.
                sqlChanged ? null : current.lastRunAt(), sqlChanged ? null : current.lastReportId(),
                sqlChanged ? null : current.lastRunBy(), sqlChanged ? null : current.lastRunStatus(),
                sqlChanged ? null : current.lastErrorCode(), sqlChanged ? null : current.lastErrorMessage(), false);

        String hash = sha256Hex(updated.sql());
        try {
            repository.update(new SavedQueryRecord(updated, hash), sqlChanged);
        } catch (SavedQueryConflictException duplicate) {
            throw new NabehException("DUPLICATE_SAVED_QUERY", "Another saved query of yours already contains this SQL",
                    duplicate);
        }
        return updated;
    }

    // ---------- Delete ----------

    /** §6.4: creator only, hard delete, idempotent 204 (a repeat delete is 204 too). */
    public void delete(String id, HttpServletRequest servletRequest) {
        CallerScope caller = resolve(servletRequest);
        SavedQueryRecord row;
        try {
            row = findFor(caller, id);
        } catch (NabehException notFound) {
            return; // already gone: DELETE stays idempotent
        }
        requireCreator(row, caller);
        // Cancel PENDING notification deliveries before deleting the saved query, because
        // fk_schedules_saved_query ON DELETE CASCADE would remove nabeh_schedules first.
        schedules.deleteBySavedQuery(id);
        repository.delete(tenantId(caller), caller.actorId(), id);
    }

    // ---------- Run ----------

    /**
     * §6.3: load in tenant → guard validate (a rejection is recorded on the favorite so the "Needs attention" badge
     * appears) → admit through the report service with the caller's idempotency key. The controller answers 202 with
     * the report status payload.
     */
    public ReportRecord run(String id, @Nullable String format, @Nullable String timezone,
            HttpServletRequest servletRequest) {
        CallerScope caller = resolve(servletRequest);
        SavedQueryRecord row = findFor(caller, id);
        SavedQuery query = row.query();

        ReportFormat runFormat = format == null || format.isBlank() ? query.format() : parseFormat(format);

        String sql = Objects.requireNonNull(query.sql(), "stored SQL must not be null");
        try {
            planner.validate(sql, QueryMode.REPORT, QueryCancellation.noop());
        } catch (GuardRejectedException e) {
            try {
                rejected(id, caller.actorId(), Instant.now(), "QUERY_REJECTED", sanitiseViolations(e.getViolations()));
            } catch (RuntimeException recordFailure) {
                log.warn("Could not record admission rejection for {}: {}", id, recordFailure.getMessage());
            }
            throw e;
        }

        ReportGenerationService.SavedQuerySnapshot snapshot = new ReportGenerationService.SavedQuerySnapshot(
                query.savedQueryId(), query.name(), sql);
        return reports.admitSavedQuery(snapshot, runFormat, timezone, extractIdempotencyKey(servletRequest), caller,
                ReportOrigin.SAVED);
    }

    // ---------- SavedQueryRunTracker ----------

    /** First write of a new attempt: unconditional (§6.5). */
    @Override
    public void queued(String savedQueryId, String reportId, String actorId, Instant at) {
        repository.recordRunQueued(savedQueryId, reportId, actorId, at);
    }

    /** Terminal write, conditional on the favorite still pointing at this report. */
    @Override
    public void finished(String savedQueryId, String reportId, ReportStatus status, @Nullable String errorCode,
            @Nullable String errorMessage) {
        repository.updateLastRun(savedQueryId, reportId, status, errorCode, errorMessage);
    }

    /** Admission-time guard rejection: FAILED + error, no report id (§6.3). */
    @Override
    public void rejected(String savedQueryId, String actorId, Instant at, String errorCode, String errorMessage) {
        repository.recordRunRejected(savedQueryId, actorId, at, errorCode, errorMessage);
    }

    // ---------- Reconciliation ----------

    /**
     * Startup reconciliation (§6.5), run after {@code failOrphans()} and {@code sweepExpired()}. A favorite still
     * marked {@code QUEUED} or {@code GENERATING} copies the linked report when that report has finished. A favorite
     * whose report is still in progress is left alone. A missing report row becomes
     * {@code FAILED}/{@code WORKER_RESTARTED} and the link is cleared.
     *
     * @return the number of stale runs marked failed
     */
    public int reconcileLastRuns(Instant now) {
        int stale = 0;
        int cleared = 0;
        for (SavedQueryRecord row : repository.findWithLastReport()) {
            SavedQuery query = row.query();
            String reportId = query.lastReportId();
            if (reportId == null) {
                continue;
            }
            boolean inFlight = query.lastRunStatus() == ReportStatus.QUEUED
                    || query.lastRunStatus() == ReportStatus.GENERATING;
            Optional<ReportRecord> report = reports.findReport(reportId);
            if (report.isEmpty()) {
                if (inFlight) {
                    repository.updateLastRun(query.savedQueryId(), reportId, ReportStatus.FAILED, "WORKER_RESTARTED",
                            "Report worker restarted; job was interrupted");
                    stale++;
                }
                repository.clearLastReport(query.savedQueryId());
                cleared++;
                continue;
            }
            if (!inFlight) {
                continue;
            }
            ReportStatus status = report.get().status();
            if (status == ReportStatus.QUEUED || status == ReportStatus.GENERATING) {
                continue;
            }
            repository.updateLastRun(query.savedQueryId(), reportId, status, report.get().errorCode(),
                    report.get().errorMessage());
            if (status == ReportStatus.FAILED || status == ReportStatus.CANCELLED) {
                stale++;
            }
        }
        if (stale > 0 || cleared > 0) {
            log.info("Saved-query reconciliation: {} stale run(s) marked failed, "
                    + "{} dangling report link(s) cleared", stale, cleared);
        }
        return stale;
    }

    // ---------- Helpers ----------

    private CallerScope resolve(HttpServletRequest servletRequest) {
        return callerResolver.resolveCaller(servletRequest);
    }

    private SavedQueryRecord findFor(CallerScope caller, String id) {
        if (id == null || !id.matches("^[A-Za-z0-9_-]{1,64}$")) {
            throw new NabehException("SAVED_QUERY_NOT_FOUND", "Saved query not found");
        }
        return repository.findInTenant(caller.tenantId(), id)
                .orElseThrow(() -> new NabehException("SAVED_QUERY_NOT_FOUND", "Saved query not found"));
    }

    private static void requireCreator(SavedQueryRecord row, CallerScope caller) {
        if (!row.query().actorId().equals(caller.actorId())) {
            throw new NabehException("SAVED_QUERY_FORBIDDEN", "Only the creator can change this saved query");
        }
    }

    private static String normalizeName(@Nullable String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_NAME_LENGTH) {
            throw new NabehException("INVALID_NAME", "Name must be 1-" + MAX_NAME_LENGTH + " characters");
        }
        return trimmed;
    }

    @Nullable
    private ReportFormat parseFormat(@Nullable String format) {
        if (format == null || format.isBlank()) {
            return null;
        }
        try {
            return ReportFormat.fromId(format);
        } catch (IllegalArgumentException e) {
            throw new NabehException("UNSUPPORTED_FORMAT", e.getMessage());
        }
    }

    private ReportFormat defaultFormat() {
        try {
            return ReportFormat.fromId(properties.getReport().getDefaultFormat());
        } catch (IllegalArgumentException e) {
            throw new NabehException("INTERNAL",
                    "Configured default report format is invalid: " + properties.getReport().getDefaultFormat(), e);
        }
    }

    /**
     * Size ceiling, trim + drop one trailing {@code;} (never collapsing whitespace — literals such as {@code 'a  b'}
     * must stay distinct, §5.1), then the consented top-level LIMIT strip (§6.1 step 4).
     */
    private static String prepareSql(@Nullable String sql, boolean stripTrailingLimit) {
        String raw = sql == null ? "" : sql;
        if (raw.getBytes(StandardCharsets.UTF_8).length > MAX_SQL_BYTES) {
            throw new NabehException("SQL_TOO_LARGE",
                    "SQL exceeds the " + (MAX_SQL_BYTES / (1024 * 1024)) + " MiB storage limit");
        }
        String normalized = raw.trim();
        if (normalized.endsWith(";")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        if (stripTrailingLimit) {
            normalized = withoutPlainTopLevelLimit(normalized);
        }
        return normalized;
    }

    /**
     * Removes the outermost plain {@code LIMIT} (no {@code OFFSET}) from the top-level SELECT only; a LIMIT inside a
     * subquery or CTE is never touched, and {@code LIMIT n, m}/{@code LIMIT n OFFSET m} are left verbatim. An
     * unparseable statement is stored verbatim — the guard reports it.
     */
    private static String withoutPlainTopLevelLimit(String sql) {
        if (sql.isEmpty()) {
            return sql;
        }
        try {
            Statement statement = CCJSqlParserUtil.parse(sql);
            if (statement instanceof Select select) {
                var limit = select.getLimit();
                // JSqlParser keeps "LIMIT n OFFSET m" split across select.getLimit()
                // (row count) and select.getOffset() (the clause); "LIMIT m, n" puts
                // the offset inside Limit. A plain LIMIT has neither.
                boolean plain = limit != null && limit.getOffset() == null && select.getOffset() == null;
                if (plain) {
                    select.setLimit(null);
                    return select.toString();
                }
            }
        } catch (Exception e) {
            return sql;
        }
        return sql;
    }

    /**
     * Read model for one row: applies per-caller visibility of the report link (§6.5) and denied-column redaction for
     * non-creators (§10).
     */
    private SavedQuery readModel(SavedQueryRecord row, CallerScope caller) {
        SavedQuery query = row.query();

        // The report is per-actor: only the run's actor (the report's owner) gets
        // the link; everyone else sees "last run by" without a link that 404s.
        @Nullable
        String lastReportId = query.lastReportId();
        if (lastReportId != null && (query.lastRunBy() == null || !query.lastRunBy().equals(caller.actorId()))) {
            lastReportId = null;
        }

        boolean creator = query.actorId().equals(caller.actorId());
        boolean redacted = !creator && query.sql() != null && needsRedaction(row);

        if (redacted) {
            return new SavedQuery(query.savedQueryId(), query.tenantId(), query.actorId(), query.name(), null,
                    query.format(), query.createdAt(), query.updatedAt(), query.lastUsedAt(), query.lastRunAt(),
                    lastReportId, query.lastRunBy(), query.lastRunStatus(), query.lastErrorCode(),
                    query.lastErrorMessage(), true);
        }
        if (Objects.equals(lastReportId, query.lastReportId())) {
            return query;
        }
        return new SavedQuery(query.savedQueryId(), query.tenantId(), query.actorId(), query.name(), query.sql(),
                query.format(), query.createdAt(), query.updatedAt(), query.lastUsedAt(), query.lastRunAt(),
                lastReportId, query.lastRunBy(), query.lastRunStatus(), query.lastErrorCode(), query.lastErrorMessage(),
                query.sqlRedacted());
    }

    /**
     * AST-only re-check of the stored statement, cached per {@code (sql_hash, model_version)} so a policy change
     * invalidates every verdict at once (§7). Only the denied-column codes trigger redaction; any other drift is
     * repaired by the creator, who sees the text regardless.
     */
    private boolean needsRedaction(SavedQueryRecord row) {
        String sql = row.query().sql();
        if (sql == null) {
            return false;
        }
        String cacheKey = row.sqlHash() + "|" + modelVersion;
        Boolean cached = redactionVerdicts.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        boolean denied;
        try {
            planner.validate(sql, QueryMode.REPORT, QueryCancellation.noop());
            denied = false;
        } catch (GuardRejectedException e) {
            denied = e.getViolations().stream()
                    .anyMatch(v -> "COLUMN_DENIED".equals(v.code()) || "STAR_SELECT_DENIED".equals(v.code()));
        } catch (RuntimeException e) {
            // A guard infrastructure failure must never publish a statement, but
            // must not hide the creator's own text either: fail towards redaction
            // for non-creators only (the creator path never reaches here).
            denied = true;
            log.warn("Redaction verdict failed for hash {}; treating as denied: {}", row.sqlHash(), e.getMessage());
        }
        redactionVerdicts.put(cacheKey, denied);
        return denied;
    }

    /**
     * Sanitised rejection summary for {@code last_error_message} (§6.5): codes plus non-sensitive tokens, but never the
     * identifier of a denied column — a favorite saved before {@code denyColumns} changed must not publish it to every
     * reader of the shared library.
     */
    public static String sanitiseViolations(List<SqlViolation> violations) {
        if (violations.isEmpty()) {
            return "SQL failed security validation";
        }
        return violations.stream().map(violation -> {
            boolean deniedCode = "COLUMN_DENIED".equals(violation.code())
                    || "STAR_SELECT_DENIED".equals(violation.code());
            String token = violation.offendingToken();
            if (deniedCode || token == null || token.isBlank()) {
                return violation.code();
            }
            return violation.code() + " (" + token + ")";
        }).collect(Collectors.joining("; "));
    }

    /**
     * Version of the guard model the verdicts were computed against: the semantic model's schema content that drives
     * {@code COLUMN_DENIED}/ {@code STAR_SELECT_DENIED}. Cached verdicts from an older model are never consulted
     * because the key changes with it.
     */
    private static String modelVersion(SemanticModel model) {
        StringBuilder fingerprint = new StringBuilder();
        fingerprint.append(model.version()).append('|').append(model.dialect());
        for (SemanticTable table : model.tables()) {
            fingerprint.append('|').append(table.name().toLowerCase(Locale.ROOT));
            table.denyColumns().stream().map(column -> column.toLowerCase(Locale.ROOT)).sorted()
                    .forEach(column -> fingerprint.append(':').append(column));
            table.columns().stream().map(SemanticColumn::name).map(column -> column.toLowerCase(Locale.ROOT)).sorted()
                    .forEach(column -> fingerprint.append('.').append(column));
        }
        return sha256Hex(fingerprint.toString());
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new NabehException("INTERNAL", "SHA-256 unavailable", e);
        }
    }

    @Nullable
    private static String extractIdempotencyKey(HttpServletRequest servletRequest) {
        String key = servletRequest.getHeader("Idempotency-Key");
        if (key == null) {
            return null;
        }
        key = key.trim();
        if (key.regionMatches(true, 0, "sched:", 0, 6)) {
            throw new NabehException("RESERVED_IDEMPOTENCY_KEY", "Idempotency-Key prefix sched: is reserved");
        }
        if (key.isBlank() || key.length() > 128) {
            return null;
        }
        return key;
    }

    private static String tenantId(CallerScope scope) {
        return scope.tenantId() == null ? "" : scope.tenantId();
    }
}
