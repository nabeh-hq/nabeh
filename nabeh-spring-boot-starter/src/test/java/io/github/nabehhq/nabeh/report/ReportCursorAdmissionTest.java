package io.github.nabehhq.nabeh.report;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.CursorExpiredException;
import io.github.nabehhq.nabeh.api.InvalidCursorException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.PaginationBudgetExceededException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportRequest;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.continuation.CursorTokenCodec;
import io.github.nabehhq.nabeh.core.continuation.InMemoryPaginationCursorStore;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.executor.StreamingQueryExecutor;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.report.render.CsvReportRenderer;
import io.github.nabehhq.nabeh.report.repository.InMemoryReportMetadataRepository;
import io.github.nabehhq.nabeh.report.repository.ReportRecord;
import io.github.nabehhq.nabeh.report.storage.LocalReportStorage;
import io.github.nabehhq.nabeh.report.support.MemoryRowStream;
import io.github.nabehhq.nabeh.report.web.NabehReportController;
import io.github.nabehhq.nabeh.report.web.NabehReportControllerAdvice;
import jakarta.servlet.http.HttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReportCursorAdmissionTest {

    @TempDir
    Path storageRoot;

    private static final CallerScope ALICE = new CallerScope("alice", "acme");
    private static final CallerScope BOB = new CallerScope("bob", "acme");

    private InMemoryReportMetadataRepository repository;
    private InMemoryPaginationCursorStore cursorStore;
    private NabehProperties properties;
    private ReportQueue queue;
    private AtomicInteger llmPlanCalls;
    private List<String> validatedSql;
    private ReportGenerationService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryReportMetadataRepository();
        cursorStore = new InMemoryPaginationCursorStore(100, Clock.systemUTC());
        properties = new NabehProperties();
        properties.getReport().setEnabled(true);
        properties.getReport().setMaxRows(10_000);
        properties.getReport().setMaxActivePerActor(5);

        queue = mock(ReportQueue.class);
        when(queue.tryAcquire()).thenReturn(true);
        doNothing().when(queue).release();
        doNothing().when(queue).submit(any());

        llmPlanCalls = new AtomicInteger();
        validatedSql = new ArrayList<>();
        SqlPlanner planner = new SqlPlanner() {
            @Override
            public PlannedSql plan(AskRequest request, CallerScope scope, QueryMode mode, PlanFeedback feedback,
                    Consumer<StageEvent> events, QueryCancellation cancellation) {
                llmPlanCalls.incrementAndGet();
                throw new AssertionError("LLM planner must not be invoked on cursor-backed report admission");
            }

            @Override
            public PlannedSql validate(String sql, QueryMode mode, QueryCancellation cancellation) {
                validatedSql.add(sql);
                return new PlannedSql(sql, "Customers", "en", List.of(), 0, Map.of(), null, false, false, null, null);
            }

            @Override
            public PlannedSql validateAndExplain(String sql, QueryMode mode, QueryCancellation cancellation) {
                return validate(sql, mode, cancellation);
            }
        };
        StreamingQueryExecutor streamingExecutor = (ds, sql, limits, consumer, cancellation) -> consumer
                .accept(new MemoryRowStream(List.of("id", "name"), List.of(List.of(1, "Ada"), List.of(2, "Grace"))));

        Clock fixedClock = Clock.fixed(Instant.parse("2026-11-25T10:00:00Z"), ZoneOffset.UTC);
        service = new ReportGenerationService(repository, new LocalReportStorage(storageRoot.toString()),
                Map.of(ReportFormat.CSV, new CsvReportRenderer()), planner, streamingExecutor, mock(DataSource.class),
                properties, queue, req -> ALICE, null, null, fixedClock, null, null, cursorStore);
    }

    @Test
    void cursorAdmissionBypassesLlmAndSelectsBaseOrRootSqlBasedOnExplicitRowLimit() throws Exception {
        long now = System.currentTimeMillis();
        String scopeKey = CursorTokenCodec.scopeKey(ALICE);
        cursorStore.save(new PaginationCursorRecord("cur-unbounded", scopeKey, "conv-1", "Show customers",
                "SELECT id, name FROM customers LIMIT 100", "SELECT id, name FROM customers", "Customers", "en", 100, 0,
                100, 500L, true, false, false, true, 0, now, now + 60_000), true);
        cursorStore.save(new PaginationCursorRecord("cur-top10", scopeKey, "conv-2", "Show top 10 customers",
                "SELECT id, name FROM customers ORDER BY id DESC LIMIT 10",
                "SELECT id, name FROM customers ORDER BY id DESC", "Top 10", "en", 10, 0, 10, null, false, false, true,
                true, 0, now, now + 60_000), true);

        ReportRecord unbounded = service.generate(
                new ReportRequest(null, "csv", null, "UTC", CursorTokenCodec.encode("cur-unbounded", 0, 100)),
                new MockHttpServletRequest());
        assertThat(unbounded.sql()).isEqualTo("SELECT id, name FROM customers");
        assertThat(unbounded.question()).isEqualTo("Show customers");

        ReportRecord top10 = service.generate(
                new ReportRequest(null, "csv", null, "UTC", CursorTokenCodec.encode("cur-top10", 0, 10)),
                new MockHttpServletRequest());
        assertThat(top10.sql()).isEqualTo("SELECT id, name FROM customers ORDER BY id DESC LIMIT 10");

        ArgumentCaptor<Runnable> workers = ArgumentCaptor.forClass(Runnable.class);
        verify(queue, Mockito.times(2)).submit(workers.capture());
        for (Runnable worker : workers.getAllValues()) {
            worker.run();
        }

        assertThat(llmPlanCalls.get()).isZero();
        assertThat(validatedSql).containsExactly("SELECT id, name FROM customers",
                "SELECT id, name FROM customers ORDER BY id DESC LIMIT 10");
        ReportRecord ready = repository.findById(unbounded.reportId()).orElseThrow();
        assertThat(ready.status()).isEqualTo(ReportStatus.READY);
        assertThat(Files.readString(storageRoot.resolve(ready.storageKey()), StandardCharsets.UTF_8)).contains("1,Ada");
    }

    @Test
    void cursorValidationEnforcesMutualExclusionScopeIsolationAndMalformedRejection() {
        long now = System.currentTimeMillis();
        cursorStore.save(new PaginationCursorRecord("cur-bob", CursorTokenCodec.scopeKey(BOB), "conv-bob", "Bob q",
                "SELECT id FROM customers LIMIT 10", "SELECT id FROM customers", "Bob", "en", 10, 0, 10, 50L, true,
                false, false, true, 0, now, now + 60_000), true);

        HttpServletRequest req = new MockHttpServletRequest();
        assertThatThrownBy(() -> service.generate(
                new ReportRequest("show customers", "csv", null, "UTC", CursorTokenCodec.encode("cur-bob", 0, 10)),
                req)).isInstanceOf(NabehException.class).extracting(e -> ((NabehException) e).getErrorCode())
                        .isEqualTo("INVALID_REQUEST");

        assertThatThrownBy(() -> service
                .generate(new ReportRequest(null, "csv", null, "UTC", CursorTokenCodec.encode("cur-bob", 0, 10)), req))
                        .isInstanceOf(CursorExpiredException.class);

        assertThatThrownBy(() -> service.generate(new ReportRequest(null, "csv", null, "UTC", "bad-cursor"), req))
                .isInstanceOf(InvalidCursorException.class);
    }

    @Test
    void reportControllerAdviceMapsCursorAndPaginationExceptionsProperly() throws Exception {
        ReportGenerationService mockService = mock(ReportGenerationService.class);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new NabehReportController(mockService, "/nabeh"))
                .setControllerAdvice(new NabehReportControllerAdvice()).build();

        doThrow(new InvalidCursorException("bad token")).when(mockService).generate(any(), any());
        mockMvc.perform(post("/nabeh/api/reports").contentType(MediaType.APPLICATION_JSON).content("""
                {"cursor":"bad","format":"csv"}
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"))
                .andExpect(jsonPath("$.message").value("The pagination cursor is invalid"));

        doThrow(new CursorExpiredException("expired")).when(mockService).generate(any(), any());
        mockMvc.perform(post("/nabeh/api/reports").contentType(MediaType.APPLICATION_JSON).content("""
                {"cursor":"v1.old","format":"csv"}
                """)).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("CURSOR_EXPIRED"))
                .andExpect(jsonPath("$.message").value("The pagination cursor has expired"));

        doThrow(new PaginationBudgetExceededException("budget", 5)).when(mockService).generate(any(), any());
        mockMvc.perform(post("/nabeh/api/reports").contentType(MediaType.APPLICATION_JSON).content("""
                {"cursor":"v1.cap","format":"csv"}
                """)).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PAGINATION_BUDGET_EXCEEDED"));
    }
}
