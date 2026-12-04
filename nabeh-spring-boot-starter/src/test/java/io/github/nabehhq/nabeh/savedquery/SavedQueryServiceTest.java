package io.github.nabehhq.nabeh.savedquery;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStage;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.executor.StreamingQueryExecutor;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.report.ReportGenerationService;
import io.github.nabehhq.nabeh.report.ReportQueue;
import io.github.nabehhq.nabeh.report.SavedQueryRunTracker;
import io.github.nabehhq.nabeh.report.render.CsvReportRenderer;
import io.github.nabehhq.nabeh.report.render.ReportFormatRenderer;
import io.github.nabehhq.nabeh.report.repository.InMemoryReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.report.storage.LocalReportStorage;
import io.github.nabehhq.nabeh.report.storage.ReportStorage;
import io.github.nabehhq.nabeh.report.support.MemoryRowStream;
import io.github.nabehhq.nabeh.report.support.ReportFixtures;
import io.github.nabehhq.nabeh.savedquery.repository.InMemorySavedQueryRepository;
import io.github.nabehhq.nabeh.savedquery.repository.InMemoryScheduleRepository;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import jakarta.servlet.http.HttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Service-level coverage for design §6: limit stripping, exact-SQL dedupe, creator-only mutation, anonymous rules,
 * tenant scoping, run-state clearing, admission snapshots, rejection bookkeeping, startup reconciliation, and
 * denied-column read redaction with its verdict cache (§13).
 */
class SavedQueryServiceTest {

    @TempDir
    Path storageRoot;

    private final InMemorySavedQueryRepository savedQueries = new InMemorySavedQueryRepository();
    private final InMemoryReportMetadataRepository reportRepository = new InMemoryReportMetadataRepository();
    private final List<String> validatedSql = new ArrayList<>();
    private final AtomicReference<SavedQueryRunTracker> tracker = new AtomicReference<>();

    private NabehProperties properties;
    private ReportQueue queue;
    private ReportStorage storage;
    private SqlPlanner planner;
    private StreamingQueryExecutor executor;
    private volatile String denySql;

    @BeforeEach
    void setUp() {
        properties = new NabehProperties();
        properties.getReport().setEnabled(true);
        properties.getReport().setMaxConcurrentReports(1);
        properties.getReport().setQueueCapacity(2);
        properties.getReport().setMaxActivePerActor(3);
        properties.getReport().setMaxRows(100);
        properties.getReport().setAllowAnonymous(true);

        queue = mock(ReportQueue.class);
        when(queue.tryAcquire()).thenReturn(true);
        doNothing().when(queue).release();
        doNothing().when(queue).submit(any());

        storage = new LocalReportStorage(storageRoot.toString());
        planner = new SqlPlanner() {
            @Override
            public PlannedSql plan(AskRequest request, CallerScope scope, QueryMode mode, PlanFeedback feedback,
                    Consumer<StageEvent> events, QueryCancellation cancellation) {
                throw new AssertionError("saved queries never plan against the model");
            }

            @Override
            public PlannedSql validate(String sql, QueryMode mode, QueryCancellation cancellation) {
                validatedSql.add(sql);
                if (sql.isBlank()) {
                    throw new GuardRejectedException("empty", sql,
                            List.of(new SqlViolation("EMPTY_SQL", "SQL statement must not be empty", null)));
                }
                if (sql.equals(denySql)) {
                    throw new GuardRejectedException("denied", sql,
                            List.of(new SqlViolation("COLUMN_DENIED", "Column is denied", "secret_token")));
                }
                return new PlannedSql(sql, "", "en", List.of(), 0, Map.of(), null, false, false, null, null);
            }

            @Override
            public PlannedSql validateAndExplain(String sql, QueryMode mode, QueryCancellation cancellation) {
                return validate(sql, mode, cancellation);
            }
        };
        executor = (dataSource, sql, limits, consumer, cancellation) -> consumer
                .accept(new MemoryRowStream(List.of("id"), List.of(List.of(1))));
    }

    // ---------- Save / edit ----------

    @Test
    void saveStripsOnlyThePlainTopLevelLimit() {
        SavedQueryService service = service();

        SavedQuery stripped = service.save("stripped", "SELECT id FROM customers LIMIT 100 ; ", true, http()).query();
        assertThat(stripped.sql()).isEqualTo("SELECT id FROM customers");

        SavedQuery offsetKept = service.save("offset", "SELECT id FROM customers LIMIT 100 OFFSET 5", true, http())
                .query();
        assertThat(offsetKept.sql()).contains("LIMIT").contains("OFFSET");

        SavedQuery innerKept = service
                .save("inner", "SELECT * FROM (SELECT id FROM customers LIMIT 5) t LIMIT 100", true, http()).query();
        assertThat(innerKept.sql()).contains("LIMIT 5").doesNotContain("LIMIT 100");

        SavedQuery verbatim = service.save("verbatim", "SELECT id FROM customers LIMIT 7", false, http()).query();
        assertThat(verbatim.sql()).contains("LIMIT 7");
    }

    @Test
    void saveDedupesExactSqlPerCreatorWithoutCollapsingWhitespace() {
        SavedQueryService service = service();

        SavedQueryService.SaveResult first = service.save("one", "SELECT 'a  b'", false, http());
        SavedQueryService.SaveResult duplicate = service.save("two", "SELECT 'a  b'", false, http());
        assertThat(duplicate.created()).isFalse();
        assertThat(duplicate.query().savedQueryId()).isEqualTo(first.query().savedQueryId());
        assertThat(duplicate.query().name()).isEqualTo("one");

        SavedQueryService.SaveResult distinct = service.save("three", "SELECT 'a b'", false, http());
        assertThat(distinct.created()).isTrue();
        assertThat(distinct.query().savedQueryId()).isNotEqualTo(first.query().savedQueryId());

        // Dedupe is per creator: another actor may store the exact same text.
        SavedQueryService bob = serviceWithResolver(request -> new CallerScope("bob"));
        assertThat(bob.save("bob's", "SELECT 'a  b'", false, http()).created()).isTrue();
    }

    @Test
    void editRejectsSqlThatDuplicatesAnotherFavorite() {
        SavedQueryService service = service();
        SavedQuery first = service.save("first", "SELECT id FROM a", false, http()).query();
        SavedQuery second = service.save("second", "SELECT id FROM b", false, http()).query();

        assertThatThrownBy(() -> service.edit(second.savedQueryId(), null, first.sql(), null, false, http()))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("DUPLICATE_SAVED_QUERY"));

        // Re-sending the identical SQL is not a change: no conflict, no state loss.
        SavedQuery unchanged = service.edit(second.savedQueryId(), "renamed", second.sql(), null, false, http());
        assertThat(unchanged.name()).isEqualTo("renamed");
        assertThat(unchanged.sql()).isEqualTo(second.sql());
    }

    @Test
    void sqlEditClearsRunStateWhileRenameKeepsIt() {
        SavedQueryService service = service();
        SavedQuery query = service.save("sales", "SELECT id FROM orders", false, http()).query();
        service.queued(query.savedQueryId(), "rep-1", "alice", Instant.now());

        SavedQuery renamed = service.edit(query.savedQueryId(), "sales renamed", null, null, false, http());
        assertThat(renamed.lastReportId()).isEqualTo("rep-1");
        assertThat(renamed.lastRunStatus()).isEqualTo(ReportStatus.QUEUED);

        SavedQuery reSql = service.edit(query.savedQueryId(), null, "SELECT id FROM orders LIMIT 5", null, false,
                http());
        assertThat(reSql.lastReportId()).isNull();
        assertThat(reSql.lastRunStatus()).isNull();
        assertThat(reSql.sql()).isEqualTo("SELECT id FROM orders LIMIT 5");
    }

    @Test
    void nameRulesAreEnforcedOnSaveAndEdit() {
        SavedQueryService service = service();

        SavedQuery padded = service.save("  padded  ", "SELECT 1", false, http()).query();
        assertThat(padded.name()).isEqualTo("padded");

        assertThatThrownBy(() -> service.save("   ", "SELECT 2", false, http())).isInstanceOfSatisfying(
                NabehException.class, e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NAME"));
        assertThatThrownBy(() -> service.save(null, "SELECT 3", false, http())).isInstanceOfSatisfying(
                NabehException.class, e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NAME"));
        assertThatThrownBy(() -> service.save("x".repeat(121), "SELECT 4", false, http())).isInstanceOfSatisfying(
                NabehException.class, e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NAME"));
        assertThatThrownBy(() -> service.edit(padded.savedQueryId(), "  ", null, null, false, http()))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_NAME"));
    }

    @Test
    void stripTrailingLimitWithoutSqlIsRejected() {
        SavedQueryService service = service();
        SavedQuery query = service.save("keep", "SELECT 1", false, http()).query();

        assertThatThrownBy(() -> service.edit(query.savedQueryId(), "renamed", null, null, true, http()))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_REQUEST"));
    }

    @Test
    void sqlAboveTheStorageCeilingIsRejected() {
        String oversized = "SELECT '" + "x".repeat((int) SavedQueryService.MAX_SQL_BYTES) + "'";

        assertThatThrownBy(() -> service().save("huge", oversized, false, http())).isInstanceOfSatisfying(
                NabehException.class, e -> assertThat(e.getErrorCode()).isEqualTo("SQL_TOO_LARGE"));
    }

    @Test
    void blankSqlIsRejectedByTheGuard() {
        assertThatThrownBy(() -> service().save("blank", "", false, http())).isInstanceOf(GuardRejectedException.class);
    }

    // ---------- Access control ----------

    @Test
    void onlyTheCreatorCanEditOrDelete() {
        SavedQueryService alice = service();
        SavedQuery query = alice.save("mine", "SELECT id FROM orders", false, http()).query();
        SavedQueryService bob = serviceWithResolver(request -> new CallerScope("bob"));

        assertThatThrownBy(() -> bob.edit(query.savedQueryId(), "hijacked", null, null, false, http()))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("SAVED_QUERY_FORBIDDEN"));
        assertThatThrownBy(() -> bob.delete(query.savedQueryId(), http())).isInstanceOfSatisfying(NabehException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo("SAVED_QUERY_FORBIDDEN"));

        alice.delete(query.savedQueryId(), http());
        alice.delete(query.savedQueryId(), http()); // idempotent repeat stays 204
        assertThatThrownBy(() -> alice.get(query.savedQueryId(), http())).isInstanceOfSatisfying(NabehException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo("SAVED_QUERY_NOT_FOUND"));
    }

    @Test
    void anonymousSaveIsDeniedWhileAnonymousRunIsAllowed() {
        SavedQueryService alice = service();
        SavedQuery query = alice.save("shared", "SELECT id FROM orders", false, http()).query();

        SavedQueryService anonymous = serviceWithResolver(request -> CallerScope.ANONYMOUS);
        assertThatThrownBy(() -> anonymous.save("anon", "SELECT 1", false, http())).isInstanceOfSatisfying(
                NabehException.class, e -> assertThat(e.getErrorCode()).isEqualTo("SAVED_QUERIES_REQUIRE_AUTH"));

        ReportRecord run = anonymous.run(query.savedQueryId(), null, null, http());
        assertThat(run.status()).isEqualTo(ReportStatus.QUEUED);
        assertThat(run.metadata().savedQueryId()).isEqualTo(query.savedQueryId());

        // ...but only while anonymous reports are allowed.
        properties.getReport().setAllowAnonymous(false);
        assertThatThrownBy(() -> serviceWithResolver(request -> CallerScope.ANONYMOUS).run(query.savedQueryId(), null,
                null, http())).isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("REPORTS_REQUIRE_AUTH"));
    }

    @Test
    void deploymentWideAndTenantScopedLibrariesNeverMix() {
        SavedQueryService deployment = service(); // alice, no tenant
        deployment.save("dep", "SELECT 1", false, http());

        SavedQueryService tenant = serviceWithResolver(scope("carol", "t1"));
        tenant.save("ten", "SELECT 2", false, http());

        assertThat(deployment.list(20, null, null, null, http()).items()).extracting(SavedQuery::name)
                .containsExactly("dep");
        assertThat(tenant.list(20, null, null, null, http()).items()).extracting(SavedQuery::name)
                .containsExactly("ten");

        // A blank tenant is deployment-wide, so it sees only the ""-tenant rows.
        SavedQueryService blank = serviceWithResolver(scope("dave", ""));
        assertThat(blank.list(20, null, null, null, http()).items()).extracting(SavedQuery::name)
                .containsExactly("dep");
    }

    // ---------- Run ----------

    @Test
    void runSnapshotsSqlAndNameIntoTheReportAndPointsTheFavoriteAtIt() {
        SavedQueryService service = service();
        SavedQuery query = service.save("Top orders", "SELECT id FROM orders", false, http()).query();

        ReportRecord run = service.run(query.savedQueryId(), null, null, http("run-key"));

        assertThat(run.sql()).isEqualTo("SELECT id FROM orders");
        assertThat(run.metadata().savedQueryId()).isEqualTo(query.savedQueryId());
        // The favorite's name is snapshotted: later renames never re-plan the job.
        assertThat(run.metadata().question()).isEqualTo("Top orders");
        assertThat(run.metadata().origin()).isEqualTo(ReportOrigin.SAVED);
        assertThat(reportRepository.findById(run.reportId())).isPresent();

        SavedQuery after = service.get(query.savedQueryId(), http());
        assertThat(after.lastReportId()).isEqualTo(run.reportId());
        assertThat(after.lastRunStatus()).isEqualTo(ReportStatus.QUEUED);
        assertThat(after.lastUsedAt()).isNotNull();

        // Idempotent retry: same report, no second admission.
        ReportRecord retry = service.run(query.savedQueryId(), null, null, http("run-key"));
        assertThat(retry.reportId()).isEqualTo(run.reportId());
        assertThat(reportRepository.size()).isEqualTo(1);

        assertThatThrownBy(() -> service.run(query.savedQueryId(), null, null, http("sched:sq:slot")))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("RESERVED_IDEMPOTENCY_KEY"));
        assertThatThrownBy(() -> service.run(query.savedQueryId(), null, null, http("Sched:sq:slot")))
                .isInstanceOfSatisfying(NabehException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("RESERVED_IDEMPOTENCY_KEY"));
    }

    @Test
    void admissionRejectionRecordsSanitisedFailureOnTheFavorite() {
        SavedQueryService service = service();
        SavedQuery query = service.save("Audit", "SELECT id FROM orders", false, http()).query();
        denySql = query.sql(); // denyColumns grew since the save

        assertThatThrownBy(() -> service.run(query.savedQueryId(), null, null, http()))
                .isInstanceOf(GuardRejectedException.class);

        SavedQuery after = service.get(query.savedQueryId(), http());
        assertThat(after.lastRunStatus()).isEqualTo(ReportStatus.FAILED);
        assertThat(after.lastErrorCode()).isEqualTo("QUERY_REJECTED");
        assertThat(after.lastErrorMessage()).contains("COLUMN_DENIED").doesNotContain("secret_token");
        assertThat(after.lastReportId()).isNull();
        // Admission failed before any report row existed.
        assertThat(reportRepository.size()).isZero();
    }

    @Test
    void reconciliationLeavesALiveReportAndFailsAMissingOne() {
        SavedQueryService service = service();
        SavedQuery live = service.save("live", "SELECT 1", false, http()).query();
        SavedQuery dead = service.save("dead", "SELECT 3", false, http()).query();
        SavedQuery dangling = service.save("dangling", "SELECT 2", false, http()).query();

        reportRepository.save(ReportFixtures.queued("rep-live", null, "alice", Instant.now()));
        reportRepository.save(
                ReportFixtures.record("rep-dead", null, "alice", ReportStatus.FAILED, ReportStage.DONE, Instant.now()));
        service.queued(live.savedQueryId(), "rep-live", "alice", Instant.now());
        service.queued(dead.savedQueryId(), "rep-dead", "alice", Instant.now());
        service.queued(dangling.savedQueryId(), "rep-gone", "alice", Instant.now());

        int stale = service.reconcileLastRuns(Instant.now());

        assertThat(stale).isEqualTo(2);
        SavedQuery afterLive = service.get(live.savedQueryId(), http());
        assertThat(afterLive.lastRunStatus()).isEqualTo(ReportStatus.QUEUED);
        assertThat(afterLive.lastReportId()).isEqualTo("rep-live");
        SavedQuery afterDead = service.get(dead.savedQueryId(), http());
        assertThat(afterDead.lastRunStatus()).isEqualTo(ReportStatus.FAILED);
        assertThat(afterDead.lastReportId()).isEqualTo("rep-dead");
        SavedQuery afterDangling = service.get(dangling.savedQueryId(), http());
        assertThat(afterDangling.lastRunStatus()).isEqualTo(ReportStatus.FAILED);
        assertThat(afterDangling.lastReportId()).isNull();
    }

    // ---------- Read redaction (§10) ----------

    @Test
    void nonCreatorsLoseSqlThatNowViolatesColumnPolicyWhileTheCreatorKeepsIt() {
        SavedQueryService service = service();
        SavedQuery query = service.save("audit", "SELECT secret_token FROM orders", false, http()).query();
        denySql = query.sql(); // the statement is denied now, not at save time

        SavedQuery creator = service.get(query.savedQueryId(), http());
        assertThat(creator.sql()).isEqualTo("SELECT secret_token FROM orders");
        assertThat(creator.sqlRedacted()).isFalse();

        int afterSave = validatedSql.size();
        SavedQueryService bob = serviceWithResolver(request -> new CallerScope("bob"));
        SavedQuery stranger = bob.get(query.savedQueryId(), http());
        assertThat(stranger.sql()).isNull();
        assertThat(stranger.sqlRedacted()).isTrue();
        assertThat(validatedSql).hasSize(afterSave + 1);

        // Verdict cached per (sql_hash, model_version): no second guard run.
        SavedQuery strangerAgain = bob.get(query.savedQueryId(), http());
        assertThat(strangerAgain.sqlRedacted()).isTrue();
        assertThat(validatedSql).hasSize(afterSave + 1);
    }

    @Test
    void verdictCacheIsScopedToTheGuardModelVersion() {
        SavedQueryService service = service();
        SavedQuery query = service.save("audit", "SELECT secret_token FROM orders", false, http()).query();
        denySql = query.sql();

        int before = validatedSql.size();
        serviceWithResolver(request -> new CallerScope("bob")).get(query.savedQueryId(), http());
        assertThat(validatedSql).hasSize(before + 1);

        // A changed semantic model must not reuse the previous verdict.
        SemanticModel changed = new SemanticModel(1, "", "h2",
                List.of(new SemanticTable("orders", "", List.of(), List.of("secret_token"), List.of(), List.of())),
                List.of(), List.of(), new SemanticSettings());
        serviceWith(request -> new CallerScope("bob"), changed).get(query.savedQueryId(), http());
        assertThat(validatedSql).hasSize(before + 2);
    }

    @Test
    void listQuerySupportsFilteringSortingRedactedCheckAndPagination() {
        SavedQueryService alice = service();
        SavedQueryService bob = serviceWithResolver(request -> new CallerScope("bob"));

        SavedQuery alpha = alice.save("Alpha", "SELECT id FROM orders", false, http()).query();
        SavedQuery secret = alice.save("Secret Audit", "SELECT secret_token FROM orders", false, http()).query();
        bob.save("Beta", "SELECT id FROM customers", false, http());
        denySql = secret.sql();

        int beforePage0 = validatedSql.size();
        SavedQueryService.ListResult page0 = bob.list(new SavedQueryService.ListQuery(0, 1, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, "name:asc"), http());
        assertThat(page0.total()).isEqualTo(3);
        assertThat(page0.totalPages()).isEqualTo(3);
        assertThat(page0.creators()).containsExactly("alice", "bob");
        assertThat(page0.items()).extracting(SavedQuery::name).containsExactly("Alpha");
        assertThat(page0.nextCursor()).isNull();
        // Deferred redaction check only validated the 1 item on page 0, not Secret Audit on page 2.
        assertThat(validatedSql.subList(beforePage0, validatedSql.size())).containsExactly(alpha.sql());

        SavedQueryService.ListResult onlyRedacted = bob.list(new SavedQueryService.ListQuery(0, 10, null, null, null,
                null, null, null, null, null, null, null, null, false, false, null, null, true, null), http());
        assertThat(onlyRedacted.items()).extracting(SavedQuery::savedQueryId).containsExactly(secret.savedQueryId());

        SavedQueryService.ListResult overflowPage = bob.list(new SavedQueryService.ListQuery(Integer.MAX_VALUE, 10,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                http());
        assertThat(overflowPage.items()).isEmpty();
        assertThat(overflowPage.total()).isEqualTo(3);

        SavedQueryService.ListResult mineOnly = alice.list(new SavedQueryService.ListQuery(0, 10, null, null, null,
                null, null, null, null, null, null, null, null, true, null, null, null, null, "name:asc"), http());
        assertThat(mineOnly.items()).extracting(SavedQuery::savedQueryId).containsExactly(alpha.savedQueryId(),
                secret.savedQueryId());

        assertThatThrownBy(() -> alice.list(new SavedQueryService.ListQuery(0, 10, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, "unknown:asc"), http()))
                        .isInstanceOfSatisfying(NabehException.class,
                                e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_REQUEST"));
    }

    // ---------- Helpers ----------

    private SavedQueryService service() {
        return serviceWithResolver(request -> new CallerScope("alice"));
    }

    private SavedQueryService serviceWithResolver(NabehCallerResolver resolver) {
        return serviceWith(resolver, model());
    }

    private SavedQueryService serviceWith(NabehCallerResolver resolver, SemanticModel model) {
        @SuppressWarnings("unchecked")
        ObjectProvider<SavedQueryRunTracker> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenAnswer(invocation -> tracker.get());
        Map<ReportFormat, ReportFormatRenderer> renderers = Map.of(ReportFormat.CSV, new CsvReportRenderer());
        ReportGenerationService reportService = new ReportGenerationService(reportRepository, storage, renderers,
                planner, executor, mock(DataSource.class), properties, queue, resolver, provider);
        SavedQueryService savedQueryService = new SavedQueryService(savedQueries, planner, reportService, properties,
                resolver, model, new InMemoryScheduleRepository(savedQueries));
        // Real wiring: report callbacks land on the service that owns the favorites.
        tracker.set(savedQueryService);
        return savedQueryService;
    }

    private static SemanticModel model() {
        return new SemanticModel(1, "", "h2", List.of(), List.of(), List.of(), new SemanticSettings());
    }

    private static NabehCallerResolver scope(String actor, String tenant) {
        return request -> new CallerScope(actor, tenant);
    }

    private static HttpServletRequest http() {
        return new MockHttpServletRequest();
    }

    private static HttpServletRequest http(String idempotencyKey) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Idempotency-Key", idempotencyKey);
        return request;
    }
}
