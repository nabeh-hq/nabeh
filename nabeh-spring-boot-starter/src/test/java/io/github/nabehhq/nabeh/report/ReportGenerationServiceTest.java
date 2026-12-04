package io.github.nabehhq.nabeh.report;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QuestionRejectedException;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportRequest;
import io.github.nabehhq.nabeh.api.ReportRowLimitExceededException;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.executor.StreamingQueryExecutor;
import io.github.nabehhq.nabeh.observe.NabehSpanLink;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.report.render.CsvReportRenderer;
import io.github.nabehhq.nabeh.report.render.ReportFormatRenderer;
import io.github.nabehhq.nabeh.report.repository.InMemoryReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.report.storage.LocalReportStorage;
import io.github.nabehhq.nabeh.report.storage.ReportStorage;
import io.github.nabehhq.nabeh.report.support.MemoryRowStream;
import io.github.nabehhq.nabeh.report.support.ReportFixtures;
import io.github.nabehhq.nabeh.savedquery.schedule.ScheduleRunListener;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import jakarta.servlet.http.HttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReportGenerationServiceTest {

    @TempDir
    Path storageRoot;

    private final InMemoryReportMetadataRepository repository = new InMemoryReportMetadataRepository();
    private final List<SqlPlanner.PlanFeedback> feedbacks = new ArrayList<>();
    private final List<QueryMode> modes = new ArrayList<>();
    private final List<String> validatedSql = new ArrayList<>();
    private final List<String> executedSql = new ArrayList<>();
    private final List<TrackedRun> trackedRuns = new ArrayList<>();
    private final AtomicReference<SavedQueryRunTracker> trackerRef = new AtomicReference<>();
    private volatile boolean explainRunaway;
    private volatile boolean guardRejectDirect;

    private NabehProperties properties;
    private ReportQueue queue;
    private ReportStorage storage;
    private SqlPlanner planner;
    private StreamingQueryExecutor executor;

    @BeforeEach
    void setUp() {
        properties = new NabehProperties();
        properties.getReport().setEnabled(true);
        properties.getReport().setMaxConcurrentReports(1);
        properties.getReport().setQueueCapacity(2);
        properties.getReport().setMaxActivePerActor(3);
        properties.getReport().setMaxRows(100);

        queue = mock(ReportQueue.class);
        when(queue.tryAcquire()).thenReturn(true);
        doNothing().when(queue).release();
        doNothing().when(queue).submit(any());

        storage = new LocalReportStorage(storageRoot.toString());
        planner = new SqlPlanner() {
            @Override
            public PlannedSql plan(AskRequest request, CallerScope scope, QueryMode mode, PlanFeedback feedback,
                    Consumer<StageEvent> events, QueryCancellation cancellation) {
                modes.add(mode);
                feedbacks.add(feedback);
                return planned("SELECT id, name FROM customers", request.question());
            }

            @Override
            public PlannedSql validate(String sql, QueryMode mode, QueryCancellation cancellation) {
                validatedSql.add(sql);
                return planned(sql, "");
            }

            @Override
            public PlannedSql validateAndExplain(String sql, QueryMode mode, QueryCancellation cancellation) {
                if (guardRejectDirect) {
                    throw new GuardRejectedException("SQL failed security validation", sql,
                            List.of(new SqlViolation("COLUMN_DENIED", "Column is denied", "salary")));
                }
                if (explainRunaway) {
                    throw new GuardRejectedException("EXPLAIN refused", sql,
                            List.of(new SqlViolation("EXPLAIN_RUNAWAY_SCAN", "estimated scan of 900000 rows", null)));
                }
                return validate(sql, mode, cancellation);
            }
        };
        executor = (dataSource, sql, limits, consumer, cancellation) -> {
            executedSql.add(sql);
            consumer.accept(
                    new MemoryRowStream(List.of("id", "name"), List.of(List.of(1, "Ada"), List.of(2, "Grace"))));
        };
    }

    @Test
    void admissionPersistsQueuedWithoutPlanningOrExecutingSql() {
        ReportRecord record = service().generate(request("show customers", "csv", null, null), http("idem-1"));

        assertThat(record.status()).isEqualTo(ReportStatus.QUEUED);
        assertThat(record.metadata().origin()).isEqualTo(ReportOrigin.QUESTION);
        assertThat(record.format()).isEqualTo(ReportFormat.CSV);
        assertThat(record.tenantId()).isEmpty();
        assertThat(record.actorId()).isEqualTo("alice");
        assertThat(modes).isEmpty();
        assertThat(repository.findById(record.reportId())).isPresent();
        verify(queue).submit(any());

        assertThatThrownBy(() -> service().generate(request("show customers", "csv", null, null), http("sched:slot")))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("RESERVED_IDEMPOTENCY_KEY"));
        assertThatThrownBy(() -> service().generate(request("show customers", "csv", null, null), http("SCHED:slot")))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("RESERVED_IDEMPOTENCY_KEY"));
    }

    @Test
    void capturedWorkerPlansAndStreamsToReadyCsv() throws Exception {
        ReportRecord queued = service().generate(request("show customers", "csv", null, null), http(null));
        runSubmittedWorker();

        ReportRecord ready = repository.findById(queued.reportId()).orElseThrow();
        assertThat(ready.status()).isEqualTo(ReportStatus.READY);
        assertThat(ready.stage()).isEqualTo(ReportStage.DONE);
        assertThat(ready.rowCount()).isEqualTo(2);
        assertThat(ready.byteSize()).isGreaterThan(0);
        assertThat(modes).containsExactly(QueryMode.REPORT);
        assertThat(feedbacks).containsExactly((SqlPlanner.PlanFeedback) null);

        Path file = storageRoot.resolve(ready.storageKey());
        assertThat(Files.exists(file)).isTrue();
        String csv = Files.readString(file, StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFFid,name\r\n");
        assertThat(csv).contains("1,Ada\r\n2,Grace\r\n");
    }

    @Test
    void idempotencyKeyReturnsExistingRecordAndDoesNotSubmitTwice() {
        ReportRecord first = service().generate(request("customers", "csv", null, null), http("same-key"));
        ReportRecord second = service().generate(request("customers", "csv", null, null), http("same-key"));

        assertThat(second.reportId()).isEqualTo(first.reportId());
        verify(queue).submit(any());
        assertThat(repository.countActive(null, "alice")).isEqualTo(1);
    }

    @Test
    void queueFullIsRejectedWithoutCreatingARow() {
        when(queue.tryAcquire()).thenReturn(false);

        assertThatThrownBy(() -> service().generate(request("customers", "csv", null, null), http(null)))
                .isInstanceOf(NabehException.class)
                .satisfies(e -> assertThat(((NabehException) e).getErrorCode()).isEqualTo("QUEUE_FULL"));
        assertThat(repository.listOwned(null, "alice", 10, null)).isEmpty();
    }

    @Test
    void queueSubmitRejectionReleasesTheSlotAndFreesTheIdempotencyKey() {
        doThrow(new RejectedExecutionException("full")).when(queue).submit(any());

        assertThatThrownBy(() -> service().generate(request("customers", "csv", null, null), http("rejected-key")))
                .isInstanceOf(NabehException.class)
                .satisfies(e -> assertThat(((NabehException) e).getErrorCode()).isEqualTo("QUEUE_UNAVAILABLE"));
        verify(queue).release();
        assertThat(repository.findByIdempotencyKey(null, "alice", "rejected-key")).isEmpty();
    }

    @Test
    void activeCapIsEnforcedPerActor() {
        properties.getReport().setMaxActivePerActor(1);
        repository.save(ReportFixtures.queued("rep-existing", null, "alice", Instant.now()));

        assertThatThrownBy(() -> service().generate(request("customers", "csv", null, null), http(null)))
                .isInstanceOf(NabehException.class)
                .satisfies(e -> assertThat(((NabehException) e).getErrorCode()).isEqualTo("TOO_MANY_ACTIVE_REPORTS"));
    }

    @Test
    void mutativeQuestionIsRejectedAtAdmission() {
        assertThatThrownBy(() -> service().generate(request("delete all customers", "csv", null, null), http(null)))
                .isInstanceOf(QuestionRejectedException.class)
                .satisfies(e -> assertThat(((QuestionRejectedException) e).getErrorCode())
                        .isEqualTo(QuestionRejectedException.MUTATIVE_INTENT));
        assertThat(repository.listOwned(null, "alice", 10, null)).isEmpty();
    }

    @Test
    void mutativeQuestionIsAcceptedWhenDmlIntentCheckIsDisabled() {
        properties.getGuard().setDmlIntentCheckEnabled(false);

        ReportRecord record = service().generate(request("delete all customers", "csv", null, null), http(null));

        assertThat(record.status()).isEqualTo(ReportStatus.QUEUED);
        verify(queue).submit(any());
    }

    @Test
    void anonymousReportsAreRejectedWhenDisabled() {
        ReportGenerationService anon = serviceWithResolver((request) -> CallerScope.ANONYMOUS);

        assertThatThrownBy(() -> anon.generate(request("customers", "csv", null, null), http(null)))
                .isInstanceOf(NabehException.class)
                .satisfies(e -> assertThat(((NabehException) e).getErrorCode()).isEqualTo("REPORTS_REQUIRE_AUTH"));
    }

    @Test
    void workerMapsPlannerRejectionToQueryRejectedAndLeavesNoFile() {
        planner = new SqlPlanner() {
            @Override
            public PlannedSql plan(AskRequest request, CallerScope scope, QueryMode mode, PlanFeedback feedback,
                    Consumer<StageEvent> events, QueryCancellation cancellation) {
                throw new NabehException("QUERY_REJECTED", "guard rejected");
            }

            @Override
            public PlannedSql validate(String sql, QueryMode mode, QueryCancellation cancellation) {
                throw new NabehException("QUERY_REJECTED", "guard rejected");
            }

            @Override
            public PlannedSql validateAndExplain(String sql, QueryMode mode, QueryCancellation cancellation) {
                throw new NabehException("QUERY_REJECTED", "guard rejected");
            }
        };
        ReportRecord queued = seedQueued("rep-fail");

        service().worker("rep-fail");

        ReportRecord failed = repository.findById(queued.reportId()).orElseThrow();
        assertThat(failed.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("QUERY_REJECTED");
        assertThat(Files.exists(storageRoot.resolve(queued.storageKey()))).isFalse();
    }

    @Test
    void workerFailsWithRowLimitCodeAndAbortsSink() {
        properties.getReport().setMaxRows(1);
        executor = (dataSource, sql, limits, consumer, cancellation) -> {
            if (limits.maxRows() == 1) {
                throw new ReportRowLimitExceededException(1, 2);
            }
            consumer.accept(new MemoryRowStream(List.of("id"), List.of(List.of(1))));
        };
        ReportRecord queued = seedQueued("rep-rowcap");

        service().worker("rep-rowcap");

        ReportRecord failed = repository.findById(queued.reportId()).orElseThrow();
        assertThat(failed.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("ROW_LIMIT_EXCEEDED");
        assertThat(Files.exists(storageRoot.resolve(queued.storageKey()))).isFalse();
    }

    @Test
    void workerFailsWithByteLimitCodeAndAbortsSink() {
        properties.getReport().setMaxBytes(5_242_880L);
        String huge = "x".repeat(6 * 1024 * 1024);
        executor = (dataSource, sql, limits, consumer, cancellation) -> consumer
                .accept(new MemoryRowStream(List.of("payload"), List.of(List.of(huge))));
        ReportRecord queued = seedQueued("rep-bytecap");

        service().worker("rep-bytecap");

        ReportRecord failed = repository.findById(queued.reportId()).orElseThrow();
        assertThat(failed.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("BYTE_LIMIT_EXCEEDED");
        assertThat(Files.exists(storageRoot.resolve(queued.storageKey()))).isFalse();
    }

    @Test
    void preStreamSqlState42ReplansExactlyOnceWithFeedback() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        executor = (dataSource, sql, limits, consumer, cancellation) -> {
            if (calls.getAndIncrement() == 0) {
                throw new SQLException("column \"name\" does not exist", "42703");
            }
            consumer.accept(new MemoryRowStream(List.of("id"), List.of(List.of(7))));
        };
        ReportRecord queued = seedQueued("rep-replan");

        service().worker("rep-replan");

        ReportRecord ready = repository.findById(queued.reportId()).orElseThrow();
        assertThat(ready.status()).isEqualTo(ReportStatus.READY);
        assertThat(ready.rowCount()).isEqualTo(1);
        assertThat(modes).containsExactly(QueryMode.REPORT, QueryMode.REPORT);
        assertThat(feedbacks).hasSize(2);
        assertThat(feedbacks.get(0)).isNull();
        assertThat(feedbacks.get(1)).isNotNull();
        assertThat(feedbacks.get(1).previousSql()).isEqualTo("SELECT id, name FROM customers");
        assertThat(feedbacks.get(1).databaseError()).contains("does not exist");
    }

    @Test
    void workerPersistsSqlSchemaMismatchWhenSqlState42SurvivesReplanning() {
        executor = (dataSource, sql, limits, consumer, cancellation) -> {
            throw new SQLException("column \"region\" does not exist", "42703");
        };
        ReportRecord queued = seedQueued("rep-drift");

        service().worker("rep-drift");

        ReportRecord failed = repository.findById(queued.reportId()).orElseThrow();
        assertThat(failed.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("SQL_SCHEMA_MISMATCH");
        assertThat(failed.errorMessage()).isEqualTo("The query no longer matches the database schema");
        assertThat(Files.exists(storageRoot.resolve(queued.storageKey()))).isFalse();
        // The question path still re-planned once before giving up.
        assertThat(modes).hasSize(2);
    }

    @Test
    void workerUnwrapsDataAccessExceptionWhenClassifyingSchemaMismatch() {
        executor = (dataSource, sql, limits, consumer, cancellation) -> {
            throw new DataAccessResourceFailureException("connection reset",
                    new SQLException("relation \"orders\" does not exist", "42P01"));
        };
        ReportRecord queued = seedQueued("rep-wrapped-drift");

        service().worker("rep-wrapped-drift");

        ReportRecord failed = repository.findById(queued.reportId()).orElseThrow();
        assertThat(failed.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("SQL_SCHEMA_MISMATCH");
        assertThat(Files.exists(storageRoot.resolve(queued.storageKey()))).isFalse();
    }

    @Test
    void lostClaimDropsTheAdmissionLink() throws Exception {
        ReportGenerationService service = service();
        seedQueued("rep-cancel-link");
        service.cancel("rep-cancel-link", null);
        ConcurrentHashMap<String, NabehSpanLink> links = admissionLinks(service);
        links.put("rep-cancel-link", new NabehSpanLink("0123456789abcdef0123456789abcdef", "0123456789abcdef"));

        service.worker("rep-cancel-link");

        assertThat(links).isEmpty();
        verify(queue).release();
    }

    @Test
    void spanStartFailureFailsTheReportAndReleasesTheQueue() throws Exception {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return "nabeh.report".equals(context.getName());
            }

            @Override
            public void onStart(Observation.Context context) {
                throw new IllegalStateException("span start failed");
            }
        });
        Map<ReportFormat, ReportFormatRenderer> renderers = Map.of(ReportFormat.CSV, new CsvReportRenderer());
        ReportGenerationService service = new ReportGenerationService(repository, storage, renderers, planner, executor,
                mock(DataSource.class), properties, queue, request -> new CallerScope("alice"), null, null,
                Clock.systemUTC(), null, registry);
        seedQueued("rep-start");

        service.worker("rep-start");

        assertThat(repository.findById("rep-start").orElseThrow().status()).isEqualTo(ReportStatus.FAILED);
        verify(queue).release();
        assertThat(admissionLinks(service)).isEmpty();
    }

    @Test
    void cancellationBeforeExecutionLeavesRowUntouchedAndNoFile() {
        ReportRecord queued = seedQueued("rep-cancel");
        service().cancel("rep-cancel", null);

        service().worker("rep-cancel");

        ReportRecord cancelled = repository.findById(queued.reportId()).orElseThrow();
        assertThat(cancelled.status()).isEqualTo(ReportStatus.CANCELLED);
        assertThat(Files.exists(storageRoot.resolve(queued.storageKey()))).isFalse();
    }

    @Test
    void deleteRemovesReadyObjectAndMarksDeleted() {
        ReportRecord queued = service().generate(request("customers", "csv", null, null), http(null));
        runSubmittedWorker();
        ReportRecord ready = repository.findById(queued.reportId()).orElseThrow();
        assertThat(ready.status()).isEqualTo(ReportStatus.READY);
        assertThat(Files.exists(storageRoot.resolve(ready.storageKey()))).isTrue();

        service().delete(ready.reportId(), null);

        assertThat(repository.findById(ready.reportId()).orElseThrow().status()).isEqualTo(ReportStatus.DELETED);
        assertThat(Files.exists(storageRoot.resolve(ready.storageKey()))).isFalse();
    }

    @Test
    void downloadRejectsNotReadyFailedAndCrossOwner() {
        ReportRecord queued = seedQueued("rep-download");
        ReportGenerationService service = service();

        assertThatThrownBy(() -> service.download("rep-download", null)).isInstanceOf(NabehException.class)
                .satisfies(e -> assertThat(((NabehException) e).getErrorCode()).isEqualTo("REPORT_NOT_READY"));

        repository.transition("rep-download", ReportStatus.QUEUED, ReportStatus.FAILED, "QUERY_FAILED", "x");
        assertThatThrownBy(() -> service.download("rep-download", null)).isInstanceOf(NabehException.class)
                .satisfies(e -> assertThat(((NabehException) e).getErrorCode()).isEqualTo("REPORT_NOT_FOUND"));

        ReportGenerationService bob = serviceWithResolver(request -> new CallerScope("bob"));
        assertThatThrownBy(() -> bob.download("rep-download", null)).isInstanceOf(NabehException.class)
                .satisfies(e -> assertThat(((NabehException) e).getErrorCode()).isEqualTo("REPORT_NOT_FOUND"));
    }

    @Test
    void downloadReadyReturnsStreamWithFilenameAndLength() throws Exception {
        ReportRecord queued = service().generate(request("customers", "csv", null, null), http(null));
        runSubmittedWorker();
        ReportRecord ready = repository.findById(queued.reportId()).orElseThrow();

        ReportGenerationService.DownloadResult result = service().download(ready.reportId(), null);

        assertThat(result.type).isEqualTo(ReportGenerationService.DownloadResult.Type.STREAM);
        assertThat(result.stream.filename).isEqualTo("report-" + ready.reportId() + ".csv");
        assertThat(result.stream.contentLength).isEqualTo(ready.byteSize());
        assertThat(result.stream.inputStream.readAllBytes()).isNotEmpty();
        result.stream.inputStream.close();
    }

    @Test
    void listUsesCursorAndExcludesDeleted() {
        ReportGenerationService service = service();
        for (int i = 0; i < 3; i++) {
            ReportRecord r = ReportFixtures.queued("rep-" + i, null, "alice",
                    Instant.parse("2026-10-25T12:00:0" + i + "Z"));
            repository.save(r);
        }
        repository.save(ReportFixtures.withStatus(
                ReportFixtures.queued("rep-deleted", null, "alice", Instant.parse("2026-10-25T12:00:09Z")),
                ReportStatus.DELETED));

        ReportGenerationService.ListResult first = service.listOwned(null, 2, null);
        assertThat(first.items).extracting(ReportRecord::reportId).containsExactly("rep-2", "rep-1");
        assertThat(first.nextCursor).isNotNull();

        ReportGenerationService.ListResult second = service.listOwned(null, 2, first.nextCursor);
        assertThat(second.items).extracting(ReportRecord::reportId).containsExactly("rep-0");

        ReportGenerationService.ListResult paged = service.listOwned(null, new ReportGenerationService.ReportListQuery(
                1, 2, null, null, null, null, null, null, null, null, null, null, null, null, null, "createdAt:asc"));
        assertThat(paged.total).isEqualTo(3);
        assertThat(paged.totalPages).isEqualTo(2);
        assertThat(paged.summary.activeCount()).isEqualTo(3);
        assertThat(paged.items).extracting(ReportRecord::reportId).containsExactly("rep-2");

        assertThatThrownBy(() -> service.listOwned(null,
                new ReportGenerationService.ReportListQuery(0, 10, null, null, null, null, null, "UNKNOWN", null, null,
                        null, null, null, null, null, null))).isInstanceOfSatisfying(NabehException.class,
                                e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_REQUEST"));
    }

    @Test
    void capabilitiesReflectAvailableRenderersAndCaps() {
        ReportGenerationService.Capabilities capabilities = service().capabilities();

        assertThat(capabilities.enabled).isTrue();
        assertThat(capabilities.formats).containsExactly("csv");
        assertThat(capabilities.maxRows).isEqualTo(100);
        assertThat(capabilities.maxBytes).isEqualTo(134_217_728L);
    }

    @Test
    void callerAllowedHidesReportsFromAnonymousCallersWhenAnonymousReportsAreDisabled() {
        ReportGenerationService.Capabilities capabilities = serviceWithResolver(request -> CallerScope.ANONYMOUS)
                .capabilities(http(null));

        assertThat(capabilities.enabled).isTrue();
        assertThat(capabilities.anonymousAllowed).isFalse();
        assertThat(capabilities.callerAllowed).isFalse();
    }

    @Test
    void callerAllowedPermitsAnonymousCallersWhenAnonymousReportsAreAllowed() {
        properties.getReport().setAllowAnonymous(true);

        ReportGenerationService.Capabilities capabilities = serviceWithResolver(request -> CallerScope.ANONYMOUS)
                .capabilities(http(null));

        assertThat(capabilities.callerAllowed).isTrue();
    }

    // ---------- Saved-query direct path (§6.3/§6.5) ----------

    @Test
    void directPathStreamsTheFavoriteSqlWithoutPlanning() throws Exception {
        trackerRef.set(recordingTracker());
        ReportRecord queued = serviceWithTracker()
                .admitSavedQuery(
                        new ReportGenerationService.SavedQuerySnapshot("sq-1", "Top customers",
                                "SELECT id, name FROM customers"),
                        ReportFormat.CSV, null, null, new CallerScope("alice"));

        assertThat(queued.metadata().question()).isEqualTo("Top customers");
        assertThat(queued.sql()).isEqualTo("SELECT id, name FROM customers");
        assertThat(queued.metadata().savedQueryId()).isEqualTo("sq-1");

        runSubmittedWorker();

        ReportRecord ready = repository.findById(queued.reportId()).orElseThrow();
        assertThat(ready.status()).isEqualTo(ReportStatus.READY);
        assertThat(ready.stage()).isEqualTo(ReportStage.DONE);
        // No prompt, no schema linking, no repair loop: the stored text is executed.
        assertThat(modes).isEmpty();
        assertThat(validatedSql).containsExactly("SELECT id, name FROM customers");
        assertThat(executedSql).containsExactly("SELECT id, name FROM customers");
        assertThat(trackedRuns).extracting(TrackedRun::kind).containsExactly("queued", "finished");
        assertThat(trackedRuns.get(1).status()).isEqualTo(ReportStatus.READY);
        assertThat(trackedRuns.get(1).savedQueryId()).isEqualTo("sq-1");
    }

    @Test
    void finishedNotifiesTheTrackerBeforeTheScheduleListener() {
        trackerRef.set(recordingTracker());
        List<String> order = new ArrayList<>();
        @SuppressWarnings("unchecked")
        ObjectProvider<ScheduleRunListener> listeners = mock(ObjectProvider.class);
        when(listeners.getIfAvailable()).thenReturn((savedQueryId, reportId, origin, status, errorCode) -> {
            order.add("listener");
            assertThat(trackedRuns).anyMatch(run -> "finished".equals(run.kind()));
            throw new IllegalStateException("listener boom");
        });
        @SuppressWarnings("unchecked")
        ObjectProvider<SavedQueryRunTracker> trackers = mock(ObjectProvider.class);
        when(trackers.getIfAvailable()).thenAnswer(invocation -> {
            order.add("tracker-lookup");
            return trackerRef.get();
        });
        Map<ReportFormat, ReportFormatRenderer> renderers = Map.of(ReportFormat.CSV, new CsvReportRenderer());
        ReportGenerationService service = new ReportGenerationService(repository, storage, renderers, planner, executor,
                mock(DataSource.class), properties, queue, request -> new CallerScope("alice"), trackers, listeners);

        ReportRecord queued = service.admitSavedQuery(
                new ReportGenerationService.SavedQuerySnapshot("sq-1", "Top customers", "SELECT id FROM customers"),
                ReportFormat.CSV, null, null, new CallerScope("alice"), ReportOrigin.SCHEDULE);
        assertThat(queued.metadata().origin()).isEqualTo(ReportOrigin.SCHEDULE);

        runSubmittedWorker();

        assertThat(repository.findById(queued.reportId()).orElseThrow().status()).isEqualTo(ReportStatus.READY);
        assertThat(order).startsWith("tracker-lookup");
        assertThat(order).contains("listener");
        assertThat(trackedRuns).extracting(TrackedRun::kind).contains("finished");
    }

    @Test
    void queuedIsEmittedOnlyAfterSubmitAcceptsTheReport() {
        trackerRef.set(recordingTracker());
        doThrow(new RejectedExecutionException("shut down")).when(queue).submit(any());

        assertThatThrownBy(() -> serviceWithTracker().admitSavedQuery(
                new ReportGenerationService.SavedQuerySnapshot("sq-1", "Any", "SELECT 1"), ReportFormat.CSV, null, null,
                new CallerScope("alice"))).isInstanceOf(NabehException.class).hasMessageContaining("unavailable");

        // The favorite is untouched: no report row, no queued marker.
        assertThat(trackedRuns).isEmpty();
        assertThat(repository.size()).isZero();
    }

    @Test
    void favoriteRunFailsAsSqlSchemaMismatchWithoutAnLlmCall() {
        trackerRef.set(recordingTracker());
        executor = (dataSource, sql, limits, consumer, cancellation) -> {
            throw new SQLException("column \"salary\" does not exist", "42P01");
        };
        ReportRecord queued = serviceWithTracker().admitSavedQuery(
                new ReportGenerationService.SavedQuerySnapshot("sq-1", "Salaries", "SELECT salary FROM employees"),
                ReportFormat.CSV, null, null, new CallerScope("alice"));
        runSubmittedWorker();

        ReportRecord failed = repository.findById(queued.reportId()).orElseThrow();
        assertThat(failed.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(failed.metadata().errorCode()).isEqualTo("SQL_SCHEMA_MISMATCH");
        assertThat(modes).isEmpty();

        TrackedRun finished = lastFinished();
        assertThat(finished.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(finished.errorCode()).isEqualTo("SQL_SCHEMA_MISMATCH");
    }

    @Test
    void explainRunawayScanClassifiesAsARunConditionNotASqlDefect() {
        trackerRef.set(recordingTracker());
        explainRunaway = true;
        ReportRecord queued = serviceWithTracker().admitSavedQuery(
                new ReportGenerationService.SavedQuerySnapshot("sq-1", "Big scan", "SELECT id FROM events"),
                ReportFormat.CSV, null, null, new CallerScope("alice"));
        runSubmittedWorker();

        ReportRecord failed = repository.findById(queued.reportId()).orElseThrow();
        assertThat(failed.status()).isEqualTo(ReportStatus.FAILED);
        // The SQL itself was never defective: a favorite must not show
        // "Needs attention" for a scan the guard refused up front (§6.5).
        assertThat(failed.metadata().errorCode()).isEqualTo("ROW_LIMIT_EXCEEDED");
        assertThat(modes).isEmpty();
        assertThat(lastFinished().errorCode()).isEqualTo("ROW_LIMIT_EXCEEDED");
    }

    @Test
    void directGuardViolationStillFailsAsQueryRejected() {
        trackerRef.set(recordingTracker());
        guardRejectDirect = true;
        ReportRecord queued = serviceWithTracker().admitSavedQuery(
                new ReportGenerationService.SavedQuerySnapshot("sq-1", "Denied column", "SELECT salary FROM employees"),
                ReportFormat.CSV, null, null, new CallerScope("alice"));
        runSubmittedWorker();

        ReportRecord failed = repository.findById(queued.reportId()).orElseThrow();
        assertThat(failed.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(failed.metadata().errorCode()).isEqualTo("QUERY_REJECTED");
        assertThat(modes).isEmpty();
        assertThat(lastFinished().errorCode()).isEqualTo("QUERY_REJECTED");
    }

    @Test
    void cancelAndDeleteNotifyTheFavoriteOfTheirTerminalStatus() {
        trackerRef.set(recordingTracker());
        ReportGenerationService service = serviceWithTracker();

        ReportRecord cancelledRun = service.admitSavedQuery(
                new ReportGenerationService.SavedQuerySnapshot("sq-c", "Cancelled", "SELECT 1"), ReportFormat.CSV, null,
                null, new CallerScope("alice"));
        service.cancel(cancelledRun.reportId(), http(null));

        ReportRecord deletedRun = service.admitSavedQuery(
                new ReportGenerationService.SavedQuerySnapshot("sq-d", "Deleted", "SELECT 2"), ReportFormat.CSV, null,
                null, new CallerScope("alice"));
        service.delete(deletedRun.reportId(), http(null));

        assertThat(trackedRuns).extracting(run -> run.kind() + ":" + run.savedQueryId() + ":" + run.status())
                .containsExactly("queued:sq-c:null", "finished:sq-c:CANCELLED", "queued:sq-d:null",
                        "finished:sq-d:DELETED");
    }

    @Test
    void lostReadyCasNotifiesTheStatusTheWorkerLostTo() {
        trackerRef.set(recordingTracker());
        AtomicReference<String> racingReport = new AtomicReference<>();
        executor = (dataSource, sql, limits, consumer, cancellation) -> {
            // a drawer cancel lands while the worker streams
            repository.transition(racingReport.get(), ReportStatus.GENERATING, ReportStatus.CANCELLED, null, null);
            consumer.accept(new MemoryRowStream(List.of("id"), List.of(List.of(1))));
        };
        ReportRecord queued = serviceWithTracker().admitSavedQuery(
                new ReportGenerationService.SavedQuerySnapshot("sq-1", "Racing", "SELECT 3"), ReportFormat.CSV, null,
                null, new CallerScope("alice"));
        racingReport.set(queued.reportId());
        runSubmittedWorker();

        ReportRecord record = repository.findById(queued.reportId()).orElseThrow();
        assertThat(record.status()).isEqualTo(ReportStatus.CANCELLED);
        TrackedRun finished = lastFinished();
        assertThat(finished.reportId()).isEqualTo(queued.reportId());
        assertThat(finished.status()).isEqualTo(ReportStatus.CANCELLED);
    }

    @Test
    void quietReportIsRunAgainFromTheFirstRow() throws Exception {
        Instant now = Instant.parse("2026-11-07T08:00:40Z");
        ReportRecord stale = ReportFixtures.record("rep-stale", null, "alice", ReportStatus.GENERATING,
                ReportStage.STREAMING, now.minusSeconds(120)).withLease("worker-dead", now.minusSeconds(90));
        repository.save(stale);
        Path partial = storageRoot.resolve(stale.storageKey());
        Files.createDirectories(partial.getParent());
        Files.writeString(partial, "partial");
        repository.save(
                ReportFixtures.queued("rep-live", null, "alice", now).withLease("worker-live", now.minusSeconds(10)));

        // Pin the service clock to the scenario's "now": the job deadline derives from the
        // record's createdAt, so a real clock makes this test fail once that date passes.
        ReportGenerationService service = serviceWithClock(Clock.fixed(now, ZoneOffset.UTC));
        assertThat(service.recoverStale(now)).isEqualTo(1);
        runSubmittedWorker();

        ReportRecord again = repository.findById("rep-stale").orElseThrow();
        assertThat(again.status()).isEqualTo(ReportStatus.READY);
        assertThat(again.attempts()).isEqualTo(1);
        assertThat(again.workerId()).isNotEqualTo("worker-dead");
        assertThat(repository.findById("rep-live").orElseThrow().status()).isEqualTo(ReportStatus.QUEUED);
        assertThat(repository.findById("rep-live").orElseThrow().attempts()).isZero();
        String csv = Files.readString(storageRoot.resolve(again.storageKey()), StandardCharsets.UTF_8);
        assertThat(csv).contains("1,Ada");
        assertThat(csv).doesNotContain("partial");
    }

    @Test
    void quietReportFailsAfterTheRecoveryLimit() {
        properties.getReport().setRecoveryAttempts(2);
        Instant now = Instant.parse("2026-11-07T08:00:40Z");
        repository.save(ReportFixtures
                .fromSavedQuery("rep-tired", null, "alice", "sq-1", "SELECT 1", ReportStatus.GENERATING,
                        ReportStage.STREAMING, now.minusSeconds(120))
                .withLease("worker-dead", now.minusSeconds(90)).withAttempts(2));
        trackerRef.set(recordingTracker());

        assertThat(serviceWithTracker().recoverStale(now)).isZero();

        ReportRecord failed = repository.findById("rep-tired").orElseThrow();
        assertThat(failed.status()).isEqualTo(ReportStatus.FAILED);
        assertThat(failed.errorCode()).isEqualTo("WORKER_RESTARTED");
        assertThat(failed.attempts()).isEqualTo(2);
        assertThat(trackedRuns).extracting(run -> run.kind() + ":" + run.status())
                .containsExactly("finished:" + ReportStatus.FAILED);
        verify(queue, never()).submit(any());
    }

    // ---------- Helpers ----------

    private ReportGenerationService service() {
        return serviceWithResolver(request -> new CallerScope("alice"));
    }

    private ReportGenerationService serviceWithResolver(NabehCallerResolver resolver) {
        Map<ReportFormat, ReportFormatRenderer> renderers = Map.of(ReportFormat.CSV, new CsvReportRenderer());
        return new ReportGenerationService(repository, storage, renderers, planner, executor, mock(DataSource.class),
                properties, queue, resolver);
    }

    private ReportGenerationService serviceWithClock(Clock clock) {
        Map<ReportFormat, ReportFormatRenderer> renderers = Map.of(ReportFormat.CSV, new CsvReportRenderer());
        return new ReportGenerationService(repository, storage, renderers, planner, executor, mock(DataSource.class),
                properties, queue, request -> new CallerScope("alice"), null, null, clock);
    }

    private ReportGenerationService serviceWithTracker() {
        return serviceWithTracker(request -> new CallerScope("alice"));
    }

    private ReportGenerationService serviceWithTracker(NabehCallerResolver resolver) {
        @SuppressWarnings("unchecked")
        ObjectProvider<SavedQueryRunTracker> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenAnswer(invocation -> trackerRef.get());
        Map<ReportFormat, ReportFormatRenderer> renderers = Map.of(ReportFormat.CSV, new CsvReportRenderer());
        return new ReportGenerationService(repository, storage, renderers, planner, executor, mock(DataSource.class),
                properties, queue, resolver, provider);
    }

    private SavedQueryRunTracker recordingTracker() {
        return new SavedQueryRunTracker() {
            @Override
            public void queued(String savedQueryId, String reportId, String actorId, Instant at) {
                trackedRuns.add(new TrackedRun("queued", savedQueryId, reportId, null, null));
            }

            @Override
            public void finished(String savedQueryId, String reportId, ReportStatus status, @Nullable String errorCode,
                    @Nullable String errorMessage) {
                trackedRuns.add(new TrackedRun("finished", savedQueryId, reportId, status, errorCode));
            }

            @Override
            public void rejected(String savedQueryId, String actorId, Instant at, String errorCode,
                    String errorMessage) {
                trackedRuns.add(new TrackedRun("rejected", savedQueryId, null, null, errorCode));
            }
        };
    }

    private TrackedRun lastFinished() {
        return trackedRuns.stream().filter(run -> "finished".equals(run.kind())).reduce((first, second) -> second)
                .orElseThrow(() -> new AssertionError("no finished event in " + trackedRuns));
    }

    private record TrackedRun(String kind, String savedQueryId, @Nullable String reportId,
            @Nullable ReportStatus status, @Nullable String errorCode) {
    }

    @SuppressWarnings("unchecked")
    private static ConcurrentHashMap<String, NabehSpanLink> admissionLinks(ReportGenerationService service)
            throws Exception {
        Field field = ReportGenerationService.class.getDeclaredField("admissionLinks");
        field.setAccessible(true);
        return (ConcurrentHashMap<String, NabehSpanLink>) field.get(service);
    }

    private ReportRecord seedQueued(String reportId) {
        ReportRecord record = ReportFixtures.queued(reportId, null, "alice", Instant.now());
        repository.save(record);
        return record;
    }

    private void runSubmittedWorker() {
        ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
        verify(queue).submit(captor.capture());
        captor.getValue().run();
    }

    private static ReportRequest request(String question, String format, String conversationId, String timezone) {
        return new ReportRequest(question, format, conversationId, timezone);
    }

    private static HttpServletRequest http(String idempotencyKey) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (idempotencyKey != null) {
            request.addHeader("Idempotency-Key", idempotencyKey);
        }
        return request;
    }

    private static SqlPlanner.PlannedSql planned(String sql, String question) {
        return new SqlPlanner.PlannedSql(sql, question, "en", List.of(), 0, Map.of(), null, false, false, null, null);
    }
}
