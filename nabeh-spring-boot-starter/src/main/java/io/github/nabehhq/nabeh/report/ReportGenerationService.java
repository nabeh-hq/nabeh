package io.github.nabehhq.nabeh.report;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.CursorExpiredException;
import io.github.nabehhq.nabeh.api.ExecutionTimeoutException;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.InvalidSqlException;
import io.github.nabehhq.nabeh.api.LlmUnavailableException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QuestionRejectedException;
import io.github.nabehhq.nabeh.api.ReportByteLimitExceededException;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportMetadata;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportRequest;
import io.github.nabehhq.nabeh.api.ReportRowLimitExceededException;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.continuation.CursorTokenCodec;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.core.executor.JdbcQueryCancellation;
import io.github.nabehhq.nabeh.core.executor.RowStream;
import io.github.nabehhq.nabeh.core.executor.StreamLimits;
import io.github.nabehhq.nabeh.core.executor.StreamingQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.DmlIntentGuard;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.observe.NabehObservationKeys;
import io.github.nabehhq.nabeh.observe.NabehObservations;
import io.github.nabehhq.nabeh.observe.NabehSpanLink;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.Report;
import io.github.nabehhq.nabeh.report.render.RenderOptions;
import io.github.nabehhq.nabeh.report.render.ReportFormatRenderer;
import io.github.nabehhq.nabeh.report.repository.ReportIdempotencyConflictException;
import io.github.nabehhq.nabeh.report.repository.ReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.ReportMetadataRepository.ExpiryFilter;
import io.github.nabehhq.nabeh.report.repository.ReportMetadataRepository.SortOrder;
import io.github.nabehhq.nabeh.report.repository.ReportMetadataRepository.StatusFilter;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.report.storage.ReportSink;
import io.github.nabehhq.nabeh.report.storage.ReportStorage;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleRunListener;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Report generation service: admission, worker state machine, cancel, delete, and sweep.
 * <p>
 * POST admission performs no LLM call and no SQL execution; it validates shape/format/DML intent, persists
 * {@code QUEUED}, enqueues, and returns {@code 202}. The worker plans and streams asynchronously.
 */
public class ReportGenerationService {

    private static final Logger log = LoggerFactory.getLogger(ReportGenerationService.class);

    private final ReportMetadataRepository repository;
    private final ReportStorage storage;
    private final Map<ReportFormat, ReportFormatRenderer> renderers;
    private final SqlPlanner planner;
    private final StreamingQueryExecutor streamingExecutor;
    private final DataSource readerDataSource;
    private final NabehProperties properties;
    private final ReportQueue queue;
    private final NabehCallerResolver callerResolver;
    private final DmlIntentGuard dmlIntentGuard;
    private final ObservationRegistry observationRegistry;
    private final @Nullable MeterRegistry meterRegistry;
    private final ConcurrentHashMap<String, NabehSpanLink> admissionLinks = new ConcurrentHashMap<>();
    private final Map<String, JdbcQueryCancellation> cancellations = new ConcurrentHashMap<>();
    /** One id for every report this process admits or is still writing. */
    private final String workerId = UUID.randomUUID().toString();
    private final @Nullable ObjectProvider<SavedQueryRunTracker> savedQueryTracker;
    private final @Nullable ObjectProvider<ScheduleRunListener> scheduleRunListener;
    private final @Nullable PaginationCursorStore cursorStore;
    /** Source of "now" for admission timestamps and the job deadline; injectable so tests can pin time. */
    private final Clock clock;

    public ReportGenerationService(ReportMetadataRepository repository, ReportStorage storage,
            Map<ReportFormat, ReportFormatRenderer> renderers, SqlPlanner planner,
            StreamingQueryExecutor streamingExecutor, DataSource readerDataSource, NabehProperties properties,
            ReportQueue queue, NabehCallerResolver callerResolver) {
        this(repository, storage, renderers, planner, streamingExecutor, readerDataSource, properties, queue,
                callerResolver, null, null);
    }

    /**
     * @param savedQueryTracker
     *            resolves the favorite run tracker lazily; the implementation depends on this service, so it is
     *            resolved through an {@code ObjectProvider} to avoid an eager dependency cycle (§6.5). Null when the
     *            saved-query feature is not wired.
     */
    public ReportGenerationService(ReportMetadataRepository repository, ReportStorage storage,
            Map<ReportFormat, ReportFormatRenderer> renderers, SqlPlanner planner,
            StreamingQueryExecutor streamingExecutor, DataSource readerDataSource, NabehProperties properties,
            ReportQueue queue, NabehCallerResolver callerResolver,
            @Nullable ObjectProvider<SavedQueryRunTracker> savedQueryTracker) {
        this(repository, storage, renderers, planner, streamingExecutor, readerDataSource, properties, queue,
                callerResolver, savedQueryTracker, null);
    }

    /**
     * @param savedQueryTracker
     *            resolves the favorite run tracker lazily; the implementation depends on this service, so it is
     *            resolved through an {@code ObjectProvider} to avoid an eager dependency cycle (§6.5). Null when the
     *            saved-query feature is not wired.
     * @param scheduleRunListener
     *            resolved at {@code finished()}, not in this constructor, for the same reason: the schedule service
     *            calls {@link #admitSavedQuery}.
     */
    public ReportGenerationService(ReportMetadataRepository repository, ReportStorage storage,
            Map<ReportFormat, ReportFormatRenderer> renderers, SqlPlanner planner,
            StreamingQueryExecutor streamingExecutor, DataSource readerDataSource, NabehProperties properties,
            ReportQueue queue, NabehCallerResolver callerResolver,
            @Nullable ObjectProvider<SavedQueryRunTracker> savedQueryTracker,
            @Nullable ObjectProvider<ScheduleRunListener> scheduleRunListener) {
        this(repository, storage, renderers, planner, streamingExecutor, readerDataSource, properties, queue,
                callerResolver, savedQueryTracker, scheduleRunListener, Clock.systemUTC());
    }

    /**
     * @param clock
     *            the time source for admission timestamps and the whole-job deadline
     */
    public ReportGenerationService(ReportMetadataRepository repository, ReportStorage storage,
            Map<ReportFormat, ReportFormatRenderer> renderers, SqlPlanner planner,
            StreamingQueryExecutor streamingExecutor, DataSource readerDataSource, NabehProperties properties,
            ReportQueue queue, NabehCallerResolver callerResolver,
            @Nullable ObjectProvider<SavedQueryRunTracker> savedQueryTracker,
            @Nullable ObjectProvider<ScheduleRunListener> scheduleRunListener, Clock clock) {
        this(repository, storage, renderers, planner, streamingExecutor, readerDataSource, properties, queue,
                callerResolver, savedQueryTracker, scheduleRunListener, clock, null, null);
    }

    public ReportGenerationService(ReportMetadataRepository repository, ReportStorage storage,
            Map<ReportFormat, ReportFormatRenderer> renderers, SqlPlanner planner,
            StreamingQueryExecutor streamingExecutor, DataSource readerDataSource, NabehProperties properties,
            ReportQueue queue, NabehCallerResolver callerResolver,
            @Nullable ObjectProvider<SavedQueryRunTracker> savedQueryTracker,
            @Nullable ObjectProvider<ScheduleRunListener> scheduleRunListener, Clock clock,
            @Nullable MeterRegistry meterRegistry, @Nullable ObservationRegistry observationRegistry) {
        this(repository, storage, renderers, planner, streamingExecutor, readerDataSource, properties, queue,
                callerResolver, savedQueryTracker, scheduleRunListener, clock, meterRegistry, observationRegistry,
                null);
    }

    public ReportGenerationService(ReportMetadataRepository repository, ReportStorage storage,
            Map<ReportFormat, ReportFormatRenderer> renderers, SqlPlanner planner,
            StreamingQueryExecutor streamingExecutor, DataSource readerDataSource, NabehProperties properties,
            ReportQueue queue, NabehCallerResolver callerResolver,
            @Nullable ObjectProvider<SavedQueryRunTracker> savedQueryTracker,
            @Nullable ObjectProvider<ScheduleRunListener> scheduleRunListener, Clock clock,
            @Nullable MeterRegistry meterRegistry, @Nullable ObservationRegistry observationRegistry,
            @Nullable PaginationCursorStore cursorStore) {
        this(repository, storage, renderers, planner, streamingExecutor, readerDataSource, properties, queue,
                callerResolver, savedQueryTracker, scheduleRunListener, clock, meterRegistry, observationRegistry,
                cursorStore, null);
    }

    public ReportGenerationService(ReportMetadataRepository repository, ReportStorage storage,
            Map<ReportFormat, ReportFormatRenderer> renderers, SqlPlanner planner,
            StreamingQueryExecutor streamingExecutor, DataSource readerDataSource, NabehProperties properties,
            ReportQueue queue, NabehCallerResolver callerResolver,
            @Nullable ObjectProvider<SavedQueryRunTracker> savedQueryTracker,
            @Nullable ObjectProvider<ScheduleRunListener> scheduleRunListener, Clock clock,
            @Nullable MeterRegistry meterRegistry, @Nullable ObservationRegistry observationRegistry,
            @Nullable PaginationCursorStore cursorStore, @Nullable LanguagePacks languagePacks) {
        this.clock = Objects.requireNonNull(clock);
        this.meterRegistry = meterRegistry;
        this.observationRegistry = NabehObservations.registry(observationRegistry);
        this.repository = Objects.requireNonNull(repository);
        this.storage = Objects.requireNonNull(storage);
        this.renderers = Objects.requireNonNull(renderers);
        this.planner = Objects.requireNonNull(planner);
        this.streamingExecutor = Objects.requireNonNull(streamingExecutor);
        this.readerDataSource = Objects.requireNonNull(readerDataSource);
        this.properties = Objects.requireNonNull(properties);
        this.queue = Objects.requireNonNull(queue);
        this.callerResolver = Objects.requireNonNull(callerResolver);
        this.savedQueryTracker = savedQueryTracker;
        this.scheduleRunListener = scheduleRunListener;
        this.cursorStore = cursorStore;
        // Admission uses the same built-in/configured language packs as the planner.
        this.dmlIntentGuard = new DmlIntentGuard(languagePacks != null ? languagePacks : LanguagePacks.loadDefault());
    }

    private Report report() {
        return properties.getReport();
    }

    // ---------- Admission ----------

    public ReportRecord generate(ReportRequest request, HttpServletRequest servletRequest) {
        CallerScope scope = callerResolver.resolveCaller(servletRequest);
        if (CallerScope.ANONYMOUS.equals(scope) && !report().isAllowAnonymous()) {
            throw new NabehException("REPORTS_REQUIRE_AUTH", "Anonymous reports are disabled");
        }

        String rawQuestion = request.question();
        String rawCursor = request.cursor();
        boolean hasQuestion = rawQuestion != null && !rawQuestion.isBlank();
        boolean hasCursor = rawCursor != null && !rawCursor.isBlank();
        if (hasQuestion && hasCursor) {
            throw new NabehException("INVALID_REQUEST", "Provide either question or cursor, not both");
        }
        if (!hasQuestion && !hasCursor) {
            throw new NabehException("INVALID_QUESTION", "Question must not be blank");
        }

        final String question;
        final @Nullable String precomputedSql;
        @Nullable
        String resolvedConversationId = normalizeConversationId(request.conversationId());
        if (hasCursor) {
            if (cursorStore == null) {
                throw new NabehException("INVALID_CURSOR", "Cursor-based reports are unavailable");
            }
            CursorTokenCodec.DecodedCursor decoded = CursorTokenCodec.decode(rawCursor);
            PaginationCursorRecord cursorRec = cursorStore
                    .findById(CursorTokenCodec.scopeKey(scope), decoded.cursorId())
                    .orElseThrow(() -> new CursorExpiredException(
                            "Pagination cursor has expired or is no longer available"));
            precomputedSql = cursorRec.explicitRowLimit() ? cursorRec.rootSql() : cursorRec.baseSql();
            question = cursorRec.rootQuestion();
            if (resolvedConversationId == null && cursorRec.conversationId() != null) {
                resolvedConversationId = normalizeConversationId(cursorRec.conversationId());
            }
        } else {
            precomputedSql = null;
            question = rawQuestion;
            if (question.length() > report().getMaxQuestionLength()) {
                throw new NabehException("INVALID_QUESTION", "Question length (" + question.length()
                        + " chars) exceeds maximum allowed (" + report().getMaxQuestionLength() + ")");
            }
        }

        ReportFormat format;
        try {
            format = ReportFormat
                    .fromId(request.format() == null || request.format().isBlank() ? report().getDefaultFormat()
                            : request.format());
        } catch (IllegalArgumentException e) {
            throw new NabehException("UNSUPPORTED_FORMAT", e.getMessage());
        }
        if (!renderers.containsKey(format)) {
            throw new NabehException("UNSUPPORTED_FORMAT", "Report format not available: " + format.id());
        }

        ZoneId zone;
        try {
            zone = ZoneId.of(request.timezone() == null || request.timezone().isBlank() ? "UTC" : request.timezone());
        } catch (Exception e) {
            throw new NabehException("INVALID_QUESTION", "Invalid timezone: " + request.timezone());
        }
        String timezone = zone.getId();

        if (!hasCursor && properties.getGuard() != null && properties.getGuard().isDmlIntentCheckEnabled()
                && dmlIntentGuard.check(question).mutative()) {
            throw new QuestionRejectedException(QuestionRejectedException.MUTATIVE_INTENT_MESSAGE,
                    QuestionRejectedException.MUTATIVE_INTENT);
        }

        String tenantId = scope.tenantId() == null ? "" : scope.tenantId();
        String idempotencyKey = extractIdempotencyKey(servletRequest);

        if (idempotencyKey != null) {
            Optional<ReportRecord> existing = repository.findByIdempotencyKey(tenantId, scope.actorId(),
                    idempotencyKey);
            if (existing.isPresent()) {
                return existing.get();
            }
        }

        if (repository.countActive(tenantId, scope.actorId()) >= report().getMaxActivePerActor()) {
            throw new NabehException("TOO_MANY_ACTIVE_REPORTS", "Maximum active reports per actor reached");
        }

        if (!queue.tryAcquire()) {
            throw new NabehException("QUEUE_FULL", "Report queue is full");
        }

        String reportId = "rep-" + UUID.randomUUID();
        String storageKey = sha256(tenantId + "|" + scope.actorId()) + "/" + reportId + "." + format.extension();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(report().getTtl());

        ReportMetadata metadata = new ReportMetadata(reportId, tenantId, scope.actorId(), question, format,
                ReportStatus.QUEUED, ReportStage.QUEUED, 0, 0, 0, now, now, expiresAt, null, null, null,
                ReportOrigin.QUESTION);
        ReportRecord record = new ReportRecord(metadata, storageKey, idempotencyKey, timezone, resolvedConversationId,
                precomputedSql).withLease(workerId, now);

        try {
            repository.save(record);
        } catch (ReportIdempotencyConflictException conflict) {
            queue.release();
            if (idempotencyKey == null) {
                throw new NabehException("INTERNAL", "Failed to persist report", conflict);
            }
            return repository.findByIdempotencyKey(tenantId, scope.actorId(), idempotencyKey)
                    .orElseThrow(() -> new NabehException("INTERNAL", "Failed to persist report", conflict));
        } catch (RuntimeException e) {
            queue.release();
            throw new NabehException("INTERNAL", "Failed to persist report", e);
        }

        try {
            rememberAdmissionLink(reportId);
            queue.submit(() -> worker(reportId));
        } catch (RejectedExecutionException e) {
            admissionLinks.remove(reportId);
            queue.release();
            // The caller received 503 and may retry with the same Idempotency-Key;
            // remove the never-run row so the key is not pinned to a failed job.
            repository.purge(reportId);
            throw new NabehException("QUEUE_UNAVAILABLE", "Report executor is unavailable", e);
        }

        return record;
    }

    // ---------- Saved-query admission ----------

    /**
     * Immutable snapshot of a favorite at run time: the report replays this SQL verbatim, so later edits or deletes
     * never affect an admitted run (§6.3).
     *
     * @param savedQueryId
     *            favorite identifier, stored on the report for traceability
     * @param name
     *            display snapshot persisted as {@code question} (NOT NULL, never re-planned)
     * @param sql
     *            the exact stored statement the worker executes
     */
    public record SavedQuerySnapshot(String savedQueryId, String name, String sql) {
    }

    /**
     * Admits a saved-query run with exactly the caps {@link #generate} applies, in the same order (§6.3): idempotency
     * lookup first, then the active cap, then the queue slot, then format availability, then the TTL. There is no guard
     * validation here — {@code SavedQueryService.run} is the single admission owner and validates before calling; the
     * worker re-validates the snapshot at execution because that is the security boundary.
     * <p>
     * The {@code queued} tracker event fires only after {@code queue.submit} accepts the report, so a failed submission
     * leaves the favorite untouched.
     */
    public ReportRecord admitSavedQuery(SavedQuerySnapshot snapshot, ReportFormat format, @Nullable String timezone,
            @Nullable String idempotencyKey, CallerScope scope) {
        return admitSavedQuery(snapshot, format, timezone, idempotencyKey, scope, ReportOrigin.SAVED);
    }

    /**
     * Admits a saved-query run. {@code origin} is {@link ReportOrigin#SAVED} for a manual run and
     * {@link ReportOrigin#SCHEDULE} for the ticker. There is no request field a client can set to {@code SCHEDULE}.
     */
    public ReportRecord admitSavedQuery(SavedQuerySnapshot snapshot, ReportFormat format, @Nullable String timezone,
            @Nullable String idempotencyKey, CallerScope scope, ReportOrigin origin) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        if (CallerScope.ANONYMOUS.equals(scope) && !report().isAllowAnonymous()) {
            throw new NabehException("REPORTS_REQUIRE_AUTH", "Anonymous reports are disabled");
        }
        if (!renderers.containsKey(format)) {
            throw new NabehException("UNSUPPORTED_FORMAT", "Report format not available: " + format.id());
        }

        ZoneId zone;
        try {
            zone = ZoneId.of(timezone == null || timezone.isBlank() ? "UTC" : timezone);
        } catch (Exception e) {
            throw new NabehException("INVALID_QUESTION", "Invalid timezone: " + timezone);
        }
        String zoneId = zone.getId();

        String tenantId = tenantId(scope);

        if (idempotencyKey != null) {
            Optional<ReportRecord> existing = repository.findByIdempotencyKey(tenantId, scope.actorId(),
                    idempotencyKey);
            if (existing.isPresent()) {
                return existing.get();
            }
        }

        if (repository.countActive(tenantId, scope.actorId()) >= report().getMaxActivePerActor()) {
            throw new NabehException("TOO_MANY_ACTIVE_REPORTS", "Maximum active reports per actor reached");
        }

        if (!queue.tryAcquire()) {
            throw new NabehException("QUEUE_FULL", "Report queue is full");
        }

        String reportId = "rep-" + UUID.randomUUID();
        String storageKey = sha256(tenantId + "|" + scope.actorId()) + "/" + reportId + "." + format.extension();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(report().getTtl());

        ReportMetadata metadata = new ReportMetadata(reportId, tenantId, scope.actorId(), snapshot.name(), format,
                ReportStatus.QUEUED, ReportStage.QUEUED, 0, 0, 0, now, now, expiresAt, null, null,
                snapshot.savedQueryId(), origin);
        ReportRecord record = new ReportRecord(metadata, storageKey, idempotencyKey, zoneId, null, snapshot.sql())
                .withLease(workerId, now);

        try {
            repository.save(record);
        } catch (ReportIdempotencyConflictException conflict) {
            queue.release();
            if (idempotencyKey == null) {
                throw new NabehException("INTERNAL", "Failed to persist report", conflict);
            }
            return repository.findByIdempotencyKey(tenantId, scope.actorId(), idempotencyKey)
                    .orElseThrow(() -> new NabehException("INTERNAL", "Failed to persist report", conflict));
        } catch (RuntimeException e) {
            queue.release();
            throw new NabehException("INTERNAL", "Failed to persist report", e);
        }

        try {
            rememberAdmissionLink(reportId);
            queue.submit(() -> worker(reportId));
        } catch (RejectedExecutionException e) {
            admissionLinks.remove(reportId);
            queue.release();
            // The caller received 503 and may retry with the same Idempotency-Key;
            // remove the never-run row so the key is not pinned to a failed job.
            repository.purge(reportId);
            throw new NabehException("QUEUE_UNAVAILABLE", "Report executor is unavailable", e);
        }

        // Submission accepted: the favorite now points at this report (§6.5).
        SavedQueryRunTracker tracker = tracker();
        if (tracker != null) {
            try {
                tracker.queued(snapshot.savedQueryId(), reportId, scope.actorId(), now);
            } catch (RuntimeException e) {
                log.warn("Saved-query tracker.queued failed for {}: {}", snapshot.savedQueryId(), e.getMessage());
            }
        }

        return record;
    }

    // ---------- Poll ----------

    public ReportRecord getReport(String reportId, HttpServletRequest servletRequest) {
        ReportRecord record = requireOwned(reportId, servletRequest);
        if (record.status() == ReportStatus.DELETED) {
            throw new NabehException("REPORT_NOT_FOUND", "Report not found");
        }
        return record;
    }

    // ---------- Download ----------

    public DownloadResult download(String reportId, HttpServletRequest servletRequest) {
        ReportRecord record = requireOwned(reportId, servletRequest);

        if (record.status() != ReportStatus.READY) {
            if (record.status() == ReportStatus.QUEUED || record.status() == ReportStatus.GENERATING) {
                throw new NabehException("REPORT_NOT_READY", "Report is not ready");
            }
            // FAILED, CANCELLED, DELETED are 404: an artifact will never exist.
            throw new NabehException("REPORT_NOT_FOUND", "Report not found");
        }

        if (report().getS3().isPresignedDownload() && storage.supportsPresignedUrls()) {
            Optional<String> url = storage.presignedGetUrl(record.storageKey(), report().getS3().getPresignedTtl(),
                    "report-" + reportId + "." + record.format().extension());
            if (url.isPresent()) {
                return new DownloadResult(DownloadResult.Type.PRE_SIGNED, url.get(), null);
            }
            // Presigning is an optimization, not a requirement: fall through to the
            // streamed download so a signing hiccup does not fail the report.
        }

        try {
            DownloadResult.InputStreamResult stream = new DownloadResult.InputStreamResult();
            stream.inputStream = storage.openStream(record.storageKey());
            stream.contentType = record.format().contentType();
            stream.contentLength = record.byteSize();
            stream.filename = "report-" + reportId + "." + record.format().extension();
            return new DownloadResult(DownloadResult.Type.STREAM, null, stream);
        } catch (Exception e) {
            throw new NabehException("STORAGE_ERROR", "Failed to open report download", e);
        }
    }

    // ---------- Cancel ----------

    public void cancel(String reportId, HttpServletRequest servletRequest) {
        ReportRecord record = requireOwned(reportId, servletRequest);
        // A worker can claim QUEUED -> GENERATING between our read and our CAS.
        // Retry with the fresh state so cancel still wins instead of leaving the
        // report to finish READY (or fail with TIMEOUT) under a stale status.
        boolean cancelled = false;
        for (int attempt = 0; attempt < 4; attempt++) {
            ReportStatus status = record.status();
            if (status != ReportStatus.QUEUED && status != ReportStatus.GENERATING) {
                return; // READY, FAILED, CANCELLED, DELETED: idempotent no-op.
            }
            if (repository.transition(reportId, status, ReportStatus.CANCELLED, null, null)) {
                cancelled = true;
                break;
            }
            record = repository.findOwned(tenantId(record), record.actorId(), reportId).orElse(null);
            if (record == null) {
                return;
            }
        }

        JdbcQueryCancellation cancellation = cancellations.get(reportId);
        if (cancellation != null) {
            cancellation.cancel();
        }
        // §6.5: a drawer action must not leave the favorite "Running" forever. When
        // no CAS succeeded the winner already notified its own status.
        if (cancelled) {
            notifyFinished(record, ReportStatus.CANCELLED, null, null);
        }
    }

    // ---------- Delete ----------

    public void delete(String reportId, HttpServletRequest servletRequest) {
        ReportRecord record = requireOwned(reportId, servletRequest);
        // The object is deleted first per design: if that fails, the status is left
        // untouched so the caller can retry. A worker can still commit and CAS
        // GENERATING -> READY between our read and our CAS, so retry with the fresh
        // state and delete again if a late commit recreated the object.
        for (int attempt = 0; attempt < 4; attempt++) {
            if (record.status() == ReportStatus.DELETED) {
                return;
            }

            try {
                storage.delete(record.storageKey());
            } catch (Exception e) {
                throw new NabehException("STORAGE_ERROR", "Failed to delete report object", e);
            }

            if (record.status() == ReportStatus.QUEUED || record.status() == ReportStatus.GENERATING) {
                JdbcQueryCancellation cancellation = cancellations.get(reportId);
                if (cancellation != null) {
                    cancellation.cancel();
                }
            }

            if (repository.transition(reportId, record.status(), ReportStatus.DELETED, null, null)) {
                // §6.5: the favorite keeps a link to a deleted report otherwise.
                notifyFinished(record, ReportStatus.DELETED, null, null);
                return;
            }
            ReportRecord current = repository.findOwned(tenantId(record), record.actorId(), reportId).orElse(null);
            if (current == null || current.status() == ReportStatus.DELETED) {
                return;
            }
            record = current;
        }
        throw new NabehException("INTERNAL", "Failed to mark report deleted");
    }

    // ---------- List ----------

    public ListResult listOwned(HttpServletRequest servletRequest, int limit, @Nullable String cursor) {
        return listOwned(servletRequest, new ReportListQuery(0, limit, cursor, null, null, null, null, null, null, null,
                null, null, null, null, null, null));
    }

    public ListResult listOwned(HttpServletRequest servletRequest, ReportListQuery query) {
        CallerScope scope = resolveCaller(servletRequest);
        ReportMetadataRepository.decodeCursor(query.cursor());
        int effectiveSize = query.size() <= 0 ? 20 : Math.min(Math.max(query.size(), 1), 100);
        int pageIndex = Math.max(query.page(), 0);

        StatusFilter parsedStatus = parseListStatus(query.status());
        ReportOrigin parsedOrigin = parseListOrigin(query.origin());
        ReportFormat parsedFormat = parseListFormat(query.format());
        ExpiryFilter parsedExpiry = parseListExpiry(query.expiry());
        SortOrder parsedSort = parseListSort(query.sort());
        requireNonNegative(query.minRows(), "minRows");
        requireNonNegative(query.maxRows(), "maxRows");
        requireNonNegative(query.minBytes(), "minBytes");
        requireNonNegative(query.maxBytes(), "maxBytes");

        ReportMetadataRepository.Query repoQuery = new ReportMetadataRepository.Query(pageIndex, effectiveSize,
                query.cursor(), query.q(), query.savedQueryId(), query.createdFrom(), query.createdTo(), parsedStatus,
                parsedOrigin, parsedFormat, parsedExpiry, query.minRows(), query.maxRows(), query.minBytes(),
                query.maxBytes(), parsedSort);
        ReportMetadataRepository.Page page = repository.queryOwned(tenantId(scope), scope.actorId(), repoQuery,
                clock.instant());
        return new ListResult(page.items(), page.nextCursor(), page.page(), page.size(), page.total(),
                page.totalPages(), page.summary());
    }

    private static void requireNonNegative(@Nullable Long value, String field) {
        if (value != null && value < 0) {
            throw new NabehException("INVALID_REQUEST", field + " must be >= 0");
        }
    }

    private static @Nullable StatusFilter parseListStatus(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "ACTIVE" -> new StatusFilter.Active();
            case "READY" -> new StatusFilter.Ready();
            case "EXPIRED" -> new StatusFilter.Expired();
            case "QUEUED", "GENERATING", "FAILED", "CANCELLED" -> new StatusFilter.Exact(ReportStatus.valueOf(upper));
            default -> throw new NabehException("INVALID_REQUEST", "Unsupported status filter: " + raw);
        };
    }

    private static @Nullable ReportOrigin parseListOrigin(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ReportOrigin.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new NabehException("INVALID_REQUEST", "Unsupported origin filter: " + raw);
        }
    }

    private static @Nullable ReportFormat parseListFormat(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ReportFormat.fromId(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new NabehException("INVALID_REQUEST", "Unsupported format filter: " + raw);
        }
    }

    private static @Nullable ExpiryFilter parseListExpiry(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "all" -> null;
            case "active" -> ExpiryFilter.ACTIVE;
            case "soon" -> ExpiryFilter.SOON;
            case "expired" -> ExpiryFilter.EXPIRED;
            default -> throw new NabehException("INVALID_REQUEST", "Unsupported expiry filter: " + raw);
        };
    }

    private static SortOrder parseListSort(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return SortOrder.CREATED_DESC;
        }
        return switch (raw.trim()) {
            case "createdAt:desc" -> SortOrder.CREATED_DESC;
            case "createdAt:asc" -> SortOrder.CREATED_ASC;
            case "updatedAt:desc" -> SortOrder.UPDATED_DESC;
            case "updatedAt:asc" -> SortOrder.UPDATED_ASC;
            case "byteSize:desc" -> SortOrder.BYTE_SIZE_DESC;
            case "byteSize:asc" -> SortOrder.BYTE_SIZE_ASC;
            case "rowCount:desc" -> SortOrder.ROW_COUNT_DESC;
            case "rowCount:asc" -> SortOrder.ROW_COUNT_ASC;
            case "expiresAt:asc" -> SortOrder.EXPIRES_ASC;
            case "expiresAt:desc" -> SortOrder.EXPIRES_DESC;
            default -> throw new NabehException("INVALID_REQUEST", "Unsupported sort: " + raw);
        };
    }

    // ---------- Capabilities ----------

    public Capabilities capabilities() {
        List<String> formats = new ArrayList<>(renderers.size());
        for (ReportFormat format : renderers.keySet()) {
            formats.add(format.id());
        }
        formats.sort(Comparator.naturalOrder());
        return new Capabilities(report().isEnabled(), formats, report().getMaxRows(), report().getMaxBytes(),
                report().isAllowAnonymous(), report().isEnabled());
    }

    /**
     * Capabilities for the current caller. The UI uses {@code callerAllowed} to hide the export menu for an anonymous
     * caller when anonymous reports are disabled; the endpoint stays available so the UI can distinguish "disabled"
     * from "not permitted".
     */
    public Capabilities capabilities(HttpServletRequest servletRequest) {
        Capabilities base = capabilities();
        CallerScope scope = resolveCaller(servletRequest);
        boolean anonymous = CallerScope.ANONYMOUS.equals(scope);
        boolean callerAllowed = base.enabled && (!anonymous || base.anonymousAllowed);
        return new Capabilities(base.enabled, base.formats, base.maxRows, base.maxBytes, base.anonymousAllowed,
                callerAllowed);
    }

    // ---------- Worker ----------

    public void worker(String reportId) {
        try {
            boolean claimed = repository.transition(reportId, ReportStatus.QUEUED, ReportStatus.GENERATING, null, null);
            if (!claimed) {
                return; // cancelled or deleted
            }

            Optional<ReportRecord> fetched = repository.findById(reportId);
            if (fetched.isEmpty()) {
                return;
            }
            ReportRecord record = fetched.get();

            JdbcQueryCancellation cancellation = new JdbcQueryCancellation();
            cancellations.put(reportId, cancellation);
            try {
                // Close the race where a cancel CASes GENERATING -> CANCELLED after the
                // worker's claim but before the token is in the map: the cancel then cannot
                // find a token to signal. Re-reading the status after publishing the token
                // guarantees either cancel sees the token or the worker sees CANCELLED.
                if (repository.findById(reportId).map(latest -> latest.status() != ReportStatus.GENERATING)
                        .orElse(true)) {
                    return;
                }

                ReportSink sink = null;
                boolean committed = false;
                NabehSpanLink link = admissionLinks.get(reportId);
                Observation report = null;
                try {
                    report = NabehObservations.start(observationRegistry, NabehObservationKeys.REPORT, link);
                    report.lowCardinalityKeyValue("format", record.format().id());
                    ReportOrigin origin = record.metadata().origin() == null ? ReportOrigin.QUESTION
                            : record.metadata().origin();
                    report.lowCardinalityKeyValue("origin", origin.name());
                    NabehObservations.actor(report, record.actorId(), record.tenantId());
                    try (Observation.Scope reportScope = report.openScope()) {
                        try {
                            StreamOutcome outcome;
                            if (record.sql() != null && !record.sql().isBlank()) {
                                // Direct SQL replay (saved query or cursor-backed report): zero LLM calls.
                                SqlPlanner.PlannedSql planned = validateDirect(record, cancellation);
                                recordExplain(planned);
                                repository.updateProgress(reportId, ReportStage.VALIDATING, 0, 0,
                                        planned.estimatedScanRows());
                                outcome = streamOnce(reportId, record, planned, cancellation, new AtomicBoolean(false));
                            } else {
                                CallerScope scope = new CallerScope(record.actorId(),
                                        record.tenantId() == null || record.tenantId().isBlank() ? null
                                                : record.tenantId());
                                AskRequest askRequest = new AskRequest(record.question(), record.timezone(),
                                        record.conversationId(), true, null, null);

                                repository.updateProgress(reportId, ReportStage.PLANNING, 0, 0, 0);
                                SqlPlanner.PlannedSql planned = planner.plan(askRequest, scope, QueryMode.REPORT, null,
                                        event -> {
                                        }, cancellation);
                                recordExplain(planned);
                                repository.updateProgress(reportId, ReportStage.VALIDATING, 0, 0,
                                        planned.estimatedScanRows());

                                outcome = streamWithRepair(reportId, record, scope, askRequest, planned, cancellation);
                            }
                            sink = outcome.sink();

                            repository.updateProgress(reportId, ReportStage.FINALIZING, outcome.rowCount(),
                                    sink.bytesWritten(), outcome.estimatedScanRows());
                            sink.commit();
                            committed = true;

                            long bytes = sink.bytesWritten();
                            repository.updateProgress(reportId, ReportStage.DONE, outcome.rowCount(), bytes,
                                    outcome.estimatedScanRows());
                            if (!repository.transition(reportId, ReportStatus.GENERATING, ReportStatus.READY, null,
                                    null)) {
                                // A cancel/delete won the race during commit: remove the orphaned object.
                                deleteQuietly(record.storageKey());
                                // §6.5: tell the favorite the status the worker lost to, or it would
                                // stay "Running" forever after a drawer action.
                                ReportStatus lostTo = repository.findById(reportId).map(ReportRecord::status)
                                        .orElse(ReportStatus.CANCELLED);
                                notifyFinished(record, lostTo, null, null);
                            } else {
                                notifyFinished(record, ReportStatus.READY, null, null);
                            }
                            report.lowCardinalityKeyValue("outcome", "success");
                        } catch (Throwable e) {
                            failReport(reportId, record, report, sink, committed, e);
                        }
                    }
                } catch (Throwable e) {
                    // Span start failed before the work catch could record it.
                    failReport(reportId, record, report, sink, committed, e);
                } finally {
                    if (report != null) {
                        report.stop();
                    }
                }
            } finally {
                cancellations.remove(reportId);
            }
        } finally {
            admissionLinks.remove(reportId);
            queue.release();
        }
    }

    private void failReport(String reportId, ReportRecord record, @Nullable Observation report,
            @Nullable ReportSink sink, boolean committed, Throwable error) {
        if (report != null) {
            report.lowCardinalityKeyValue("outcome", "error");
            report.lowCardinalityKeyValue("error", error.getClass().getSimpleName());
            report.error(error);
        }
        if (sink != null && !committed) {
            try {
                sink.close();
            } catch (Exception closeFailure) {
                // best effort abort
            }
        } else if (committed) {
            // The object is durable but the READY transition failed; do not leave it
            // behind if no row can ever point at it.
            deleteQuietly(record.storageKey());
        }
        String code = classify(error);
        if (repository.transition(reportId, ReportStatus.GENERATING, ReportStatus.FAILED, code, safeMessage(code))) {
            notifyFinished(record, ReportStatus.FAILED, code, safeMessage(code));
        }
        // When the CAS lost, the winner (cancel/delete) already notified with its
        // own status; a duplicate FAILED write would clobber it.
        log.error("Report {} failed with {}", reportId, code, error);
    }

    private void rememberAdmissionLink(String reportId) {
        NabehSpanLink link = NabehSpanLink.capture(observationRegistry);
        if (link != null) {
            admissionLinks.put(reportId, link);
        }
    }

    private void recordExplain(SqlPlanner.PlannedSql planned) {
        if (meterRegistry == null) {
            return;
        }
        Long elapsed = planned.stageTimings().get(Stage.EXPLAIN);
        if (elapsed != null) {
            meterRegistry.timer("nabeh.stage.explain").record(Duration.ofMillis(elapsed));
        }
    }

    /**
     * Worker-side validation for a favorite snapshot: guard + EXPLAIN, no repair. EXPLAIN rejections are remapped so a
     * scan-cap refusal classifies as a run condition ({@code ROW_LIMIT_EXCEEDED}/{@code QUERY_FAILED}) instead of
     * {@code QUERY_REJECTED} — the SQL itself was never defective, so the favorite must not show "Needs attention" for
     * it (§6.5). Guard violations keep {@code QUERY_REJECTED}.
     */
    private SqlPlanner.PlannedSql validateDirect(ReportRecord record, JdbcQueryCancellation cancellation) {
        try {
            return planner.validateAndExplain(record.sql(), QueryMode.REPORT, cancellation);
        } catch (GuardRejectedException e) {
            throw explainRejection(e);
        }
    }

    private static RuntimeException explainRejection(GuardRejectedException e) {
        List<SqlViolation> violations = e.getViolations();
        boolean validationDefect = violations.isEmpty()
                || violations.stream().anyMatch(v -> !v.code().startsWith("EXPLAIN_"));
        if (validationDefect) {
            return e;
        }
        for (SqlViolation violation : violations) {
            if ("EXPLAIN_RUNAWAY_SCAN".equals(violation.code())) {
                return new DirectRejection("ROW_LIMIT_EXCEEDED",
                        "EXPLAIN estimated scan rows exceed the configured cap: " + violation.message());
            }
        }
        return new DirectRejection("QUERY_FAILED", "EXPLAIN dry-run could not be completed: "
                + violations.stream().map(SqlViolation::message).collect(Collectors.joining("; ")));
    }

    /**
     * Worker-failure code carrier for the direct path: lets {@link #classify} report an existing code for an EXPLAIN
     * outcome without changing how the question-based path classifies the same guard exception.
     */
    private static final class DirectRejection extends NabehException {
        DirectRejection(String errorCode, String message) {
            super(errorCode, message);
        }
    }

    /** Resolves the favorite tracker; null when the saved-query feature is off. */
    private @Nullable SavedQueryRunTracker tracker() {
        return savedQueryTracker == null ? null : savedQueryTracker.getIfAvailable();
    }

    /**
     * Publishes a terminal favorite state. Never throws: the favorite's run fields are a cache, and a tracker hiccup
     * must not fail the report itself.
     */
    private void notifyFinished(ReportRecord record, ReportStatus status, @Nullable String errorCode,
            @Nullable String errorMessage) {
        String savedQueryId = record.savedQueryId();
        if (savedQueryId == null) {
            return;
        }
        SavedQueryRunTracker tracker = tracker();
        if (tracker != null) {
            try {
                tracker.finished(savedQueryId, record.reportId(), status, errorCode, errorMessage);
            } catch (RuntimeException e) {
                log.warn("Saved-query tracker.finished failed for report {}: {}", record.reportId(), e.getMessage());
            }
        }
        ScheduleRunListener listener = scheduleListener();
        if (listener != null) {
            try {
                listener.onTerminal(savedQueryId, record.reportId(), record.metadata().origin(), status, errorCode);
            } catch (RuntimeException e) {
                log.warn("Schedule listener failed for report {}: {}", record.reportId(), e.getMessage());
            }
        }
    }

    private @Nullable ScheduleRunListener scheduleListener() {
        return scheduleRunListener == null ? null : scheduleRunListener.getIfAvailable();
    }

    /**
     * Whether a report row exists regardless of owner or status. Startup reconciliation uses it to prune favorite links
     * to purged reports (§6.5).
     */
    public boolean reportExists(String reportId) {
        return reportId != null && repository.findById(reportId).isPresent();
    }

    /** Ownership-bypassing lookup for startup reconciliation. */
    public Optional<ReportRecord> findReport(@Nullable String reportId) {
        if (reportId == null) {
            return Optional.empty();
        }
        return repository.findById(reportId);
    }

    /**
     * Streams one report. The sink is opened lazily inside the row consumer, so a pre-stream {@code executeQuery()}
     * failure (SQLState 42xxx) leaves no partial object and can be re-planned exactly once.
     */
    private StreamOutcome streamWithRepair(String reportId, ReportRecord record, CallerScope scope,
            AskRequest askRequest, SqlPlanner.PlannedSql firstPlan, JdbcQueryCancellation cancellation)
            throws SQLException, IOException {
        SqlPlanner.PlannedSql planned = firstPlan;
        AtomicBoolean consumerInvoked = new AtomicBoolean(false);
        try {
            return streamOnce(reportId, record, planned, cancellation, consumerInvoked);
        } catch (SQLException e) {
            if (!isSyntaxOrSchemaError(e) || consumerInvoked.get() || cancellation.isCancelled()) {
                throw e;
            }
            log.info("Report {} hit a pre-stream {} error; re-planning once", reportId, e.getSQLState());
            planned = planner.plan(askRequest, scope, QueryMode.REPORT,
                    new SqlPlanner.PlanFeedback(planned.sql(), e.getMessage()), event -> {
                    }, cancellation);
            repository.updateProgress(reportId, ReportStage.VALIDATING, 0, 0, planned.estimatedScanRows());
            return streamOnce(reportId, record, planned, cancellation, new AtomicBoolean(false));
        }
    }

    private StreamOutcome streamOnce(String reportId, ReportRecord record, SqlPlanner.PlannedSql planned,
            JdbcQueryCancellation cancellation, AtomicBoolean consumerInvoked) throws SQLException, IOException {
        ReportFormatRenderer renderer = renderers.get(record.format());
        if (renderer == null) {
            throw new NabehException("UNSUPPORTED_FORMAT", "Report format not available: " + record.format().id());
        }

        ZoneId timezone = ZoneId.of(record.timezone());
        Instant deadline = record.createdAt().plus(report().getJobTimeout());
        StreamLimits limits = new StreamLimits(report().getFetchSize(), report().getMaxRows(),
                report().getStatementTimeout(), deadline);

        AtomicReference<ReportSink> sinkRef = new AtomicReference<>();
        AtomicLong rowsSeen = new AtomicLong();
        try {
            streamingExecutor.stream(readerDataSource, planned.sql(), limits, rows -> {
                consumerInvoked.set(true);
                ReportSink rawSink = storage.openSink(record.storageKey(), record.format().contentType(),
                        report().getMaxBytes());
                ReportSink sink = new DeadlineReportSink(rawSink, deadline, clock);
                sinkRef.set(sink);
                repository.updateProgress(reportId, ReportStage.STREAMING, 0, 0, planned.estimatedScanRows());
                RenderOptions options = new RenderOptions(timezone, report().getMaxRows(), planned.estimatedScanRows(),
                        (rowCount, byteSize) -> repository.updateProgress(reportId, ReportStage.STREAMING, rowCount,
                                byteSize, planned.estimatedScanRows()));
                RowStream counting = new CountingRowStream(rows, rowsSeen);
                renderer.render(counting, sink, options);
            }, cancellation);
            ReportSink sink = sinkRef.get();
            if (sink == null) {
                throw new IOException("Report renderer completed without opening a sink");
            }
            return new StreamOutcome(sink, rowsSeen.get(), planned.estimatedScanRows());
        } catch (SQLException | IOException | RuntimeException e) {
            ReportSink sink = sinkRef.get();
            if (sink != null) {
                try {
                    sink.close();
                } catch (Exception closeFailure) {
                    // best effort abort
                }
            }
            throw e;
        }
    }

    // ---------- Maintenance ----------

    public int failOrphans(Instant now) {
        return repository.failOrphans(now, report().getHeartbeatGrace());
    }

    /** Refreshes the lease on every in-progress report this process owns. */
    public int heartbeat(Instant now) {
        return repository.heartbeat(workerId, now);
    }

    /**
     * Claims quiet in-progress reports and runs each one again from the first row. A report that has already been
     * restarted {@code recovery-attempts} times is marked {@code FAILED/WORKER_RESTARTED}. A fresh heartbeat is left
     * alone.
     *
     * @return how many reports were submitted to this process
     */
    public int recoverStale(Instant now) {
        int maxAttempts = report().getRecoveryAttempts();
        int recovered = 0;
        int failed = 0;
        boolean waitingForSlot = false;
        for (ReportRecord row : repository.findQuiet(now, report().getHeartbeatGrace())) {
            if (row.attempts() >= maxAttempts) {
                if (repository.failQuiet(row.reportId(), row.attempts(), now, report().getHeartbeatGrace())) {
                    failed++;
                    notifyFinished(row, ReportStatus.FAILED, "WORKER_RESTARTED",
                            "Report worker restarted; job was interrupted");
                }
                continue;
            }
            if (!queue.tryAcquire()) {
                waitingForSlot = true;
                break;
            }
            if (!repository.claimForRecovery(row.reportId(), row.attempts(), workerId, now,
                    report().getHeartbeatGrace())) {
                queue.release();
                continue;
            }
            deleteQuietly(row.storageKey());
            try {
                queue.submit(() -> worker(row.reportId()));
                recovered++;
            } catch (RuntimeException e) {
                queue.release();
                repository.abandonRecovery(row.reportId(), workerId);
                log.warn("Failed to submit recovered report {}: {}", row.reportId(), e.getMessage());
            }
        }
        if (recovered > 0) {
            log.info("Nabeh report recovery submitted {} quiet job(s) to run again", recovered);
        }
        if (failed > 0) {
            log.info("Nabeh report recovery marked {} quiet job(s) FAILED/WORKER_RESTARTED", failed);
        }
        if (waitingForSlot) {
            log.info("Nabeh report recovery is waiting for a queue slot");
        }
        return recovered;
    }

    public void sweepExpired(Instant now) {
        List<ReportRecord> expired = repository.findExpired(now);
        for (ReportRecord record : expired) {
            try {
                storage.delete(record.storageKey());
                repository.purge(record.reportId());
            } catch (Exception e) {
                log.warn("Failed to purge expired report {}: {}", record.reportId(), e.getMessage());
            }
        }
    }

    // ---------- Helpers ----------

    private ReportRecord requireOwned(String reportId, HttpServletRequest servletRequest) {
        if (!isValidReportId(reportId)) {
            throw new NabehException("REPORT_NOT_FOUND", "Report not found");
        }
        CallerScope scope = resolveCaller(servletRequest);
        return repository.findOwned(tenantId(scope), scope.actorId(), reportId)
                .orElseThrow(() -> new NabehException("REPORT_NOT_FOUND", "Report not found"));
    }

    private static boolean isValidReportId(@Nullable String reportId) {
        return reportId != null && reportId.matches("^[A-Za-z0-9_-]{1,64}$");
    }

    private CallerScope resolveCaller(HttpServletRequest servletRequest) {
        try {
            return callerResolver.resolveCaller(servletRequest);
        } catch (UnauthenticatedException e) {
            throw e;
        }
    }

    private static String tenantId(CallerScope scope) {
        return scope.tenantId() == null ? "" : scope.tenantId();
    }

    private static String tenantId(ReportRecord record) {
        return record.tenantId() == null ? "" : record.tenantId();
    }

    @Nullable
    private static String normalizeConversationId(@Nullable String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return null;
        }
        return conversationId.trim();
    }

    @Nullable
    private String extractIdempotencyKey(@Nullable HttpServletRequest servletRequest) {
        if (servletRequest == null) {
            return null;
        }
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

    private void deleteQuietly(String storageKey) {
        try {
            storage.delete(storageKey);
        } catch (Exception e) {
            log.warn("Failed to delete orphaned report object {}: {}", storageKey, e.getMessage());
        }
    }

    private static boolean isSyntaxOrSchemaError(SQLException e) {
        String state = e.getSQLState();
        return state != null && state.startsWith("42");
    }

    /**
     * First {@link SQLException} on the cause chain (Spring {@code DataAccessException} wrappers included); null when
     * the failure never reached a JDBC driver.
     */
    private static @Nullable SQLException unwrapSqlException(Throwable e) {
        Throwable current = e;
        for (int depth = 0; current != null && depth < 20; depth++) {
            if (current instanceof SQLException sql) {
                return sql;
            }
            current = current.getCause();
        }
        return null;
    }

    private String sha256(String input) {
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

    private String classify(Throwable e) {
        if (e instanceof ReportRowLimitExceededException) {
            return "ROW_LIMIT_EXCEEDED";
        }
        if (e instanceof ReportByteLimitExceededException) {
            return "BYTE_LIMIT_EXCEEDED";
        }
        if (e instanceof ExecutionTimeoutException) {
            return "TIMEOUT";
        }
        if (e instanceof SQLTimeoutException) {
            return "TIMEOUT";
        }
        // Direct-path EXPLAIN outcome (§6.5): carries its run-condition code so a
        // scan-cap refusal never classifies as a SQL defect.
        if (e instanceof DirectRejection direct) {
            return direct.getErrorCode();
        }
        if (e instanceof GuardRejectedException || e instanceof QuestionRejectedException) {
            return "QUERY_REJECTED";
        }
        // A schema drift failure surfaces as SQLState class 42 (undefined column/table,
        // syntax), possibly wrapped in a DataAccessException. It is a SQL defect the
        // caller can repair, distinct from a transient QUERY_FAILED, and lets a
        // saved-query favorite show "Needs attention" for the right reason (§6.5).
        SQLException sql = unwrapSqlException(e);
        if (sql != null && isSyntaxOrSchemaError(sql)) {
            return "SQL_SCHEMA_MISMATCH";
        }
        if (e instanceof InvalidSqlException || e instanceof SQLException || e instanceof LlmUnavailableException) {
            return "QUERY_FAILED";
        }
        if (e instanceof NabehException nabeh) {
            return switch (nabeh.getErrorCode()) {
                case "QUERY_REJECTED", "QUESTION_REJECTED", "MUTATIVE_INTENT", "UNSUPPORTED_SQL" -> "QUERY_REJECTED";
                case "QUERY_CANCELLED", "TIMEOUT" -> "TIMEOUT";
                case "STORAGE_ERROR" -> "STORAGE_ERROR";
                case "DIALECT_NOT_SUPPORTED" -> "DIALECT_NOT_SUPPORTED";
                case "UNSUPPORTED_FORMAT", "INVALID_QUESTION" -> "QUERY_REJECTED";
                default -> "INTERNAL";
            };
        }
        if (e instanceof IOException) {
            return "STORAGE_ERROR";
        }
        return "INTERNAL";
    }

    private static String safeMessage(String code) {
        return switch (code) {
            case "QUERY_REJECTED" -> "The generated query was rejected";
            case "QUERY_FAILED" -> "The query could not be completed";
            case "SQL_SCHEMA_MISMATCH" -> "The query no longer matches the database schema";
            case "ROW_LIMIT_EXCEEDED" -> "The report exceeded the configured row cap";
            case "BYTE_LIMIT_EXCEEDED" -> "The report exceeded the configured byte cap";
            case "TIMEOUT" -> "The report job timed out";
            case "STORAGE_ERROR" -> "A storage error occurred";
            case "DIALECT_NOT_SUPPORTED" -> "Reports are not supported on this database dialect";
            case "WORKER_RESTARTED" -> "Report worker restarted; job was interrupted";
            case "QUEUE_UNAVAILABLE" -> "Report executor is unavailable";
            default -> "Report generation failed";
        };
    }

    // ---------- Inner types ----------

    /**
     * Wraps a storage sink so the whole-job deadline is enforced on every write and before commit, not only on row
     * reads. This covers a slow renderer or storage backend after the last row has been read.
     */
    private static final class DeadlineReportSink implements ReportSink {
        private final ReportSink delegate;
        private final Instant deadline;
        private final Clock clock;
        private OutputStream stream;

        DeadlineReportSink(ReportSink delegate, Instant deadline, Clock clock) {
            this.delegate = delegate;
            this.deadline = deadline;
            this.clock = clock;
        }

        @Override
        public OutputStream out() {
            if (stream == null) {
                stream = new FilterOutputStream(delegate.out()) {
                    @Override
                    public void write(int b) throws IOException {
                        checkDeadline();
                        out.write(b);
                    }

                    @Override
                    public void write(byte[] b, int off, int len) throws IOException {
                        checkDeadline();
                        out.write(b, off, len);
                    }
                };
            }
            return stream;
        }

        @Override
        public long bytesWritten() {
            return delegate.bytesWritten();
        }

        @Override
        public void commit() throws IOException {
            checkDeadline();
            delegate.commit();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        private void checkDeadline() {
            if (deadline != null && clock.instant().isAfter(deadline)) {
                throw new ExecutionTimeoutException("Report job deadline exceeded");
            }
        }
    }

    private record StreamOutcome(ReportSink sink, long rowCount, long estimatedScanRows) {
    }

    public static class DownloadResult {
        public enum Type {
            PRE_SIGNED, STREAM
        }

        public final Type type;
        public final String url;
        public final InputStreamResult stream;

        public DownloadResult(Type type, @Nullable String url, @Nullable InputStreamResult stream) {
            this.type = type;
            this.url = url;
            this.stream = stream;
        }

        public static class InputStreamResult {
            public InputStream inputStream;
            public String contentType;
            public long contentLength;
            public String filename;
        }
    }

    public static class Capabilities {
        public final boolean enabled;
        public final List<String> formats;
        public final int maxRows;
        public final long maxBytes;
        public final boolean anonymousAllowed;
        public final boolean callerAllowed;

        public Capabilities(boolean enabled, List<String> formats, int maxRows, long maxBytes, boolean anonymousAllowed,
                boolean callerAllowed) {
            this.enabled = enabled;
            this.formats = formats;
            this.maxRows = maxRows;
            this.maxBytes = maxBytes;
            this.anonymousAllowed = anonymousAllowed;
            this.callerAllowed = callerAllowed;
        }
    }

    public record ReportListQuery(int page, int size, @Nullable String cursor, @Nullable String q,
            @Nullable String savedQueryId, @Nullable Instant createdFrom, @Nullable Instant createdTo,
            @Nullable String status, @Nullable String origin, @Nullable String format, @Nullable String expiry,
            @Nullable Long minRows, @Nullable Long maxRows, @Nullable Long minBytes, @Nullable Long maxBytes,
            @Nullable String sort) {
    }

    public static class ListResult {
        public final List<ReportRecord> items;
        public final @Nullable String nextCursor;
        public final int page;
        public final int size;
        public final int total;
        public final int totalPages;
        public final ReportMetadataRepository.Summary summary;

        public ListResult(List<ReportRecord> items, @Nullable String nextCursor) {
            this(items, nextCursor, 0, items.size(), items.size(), items.isEmpty() ? 0 : 1,
                    ReportMetadataRepository.Summary.empty());
        }

        public ListResult(List<ReportRecord> items, @Nullable String nextCursor, int page, int size, int total,
                int totalPages, ReportMetadataRepository.Summary summary) {
            this.items = items;
            this.nextCursor = nextCursor;
            this.page = page;
            this.size = size;
            this.total = total;
            this.totalPages = totalPages;
            this.summary = summary;
        }
    }
}
