package io.github.nabehhq.nabeh.mcp;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.ColumnMeta;
import io.github.nabehhq.nabeh.api.CursorExpiredException;
import io.github.nabehhq.nabeh.api.InvalidCursorException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.PageInfo;
import io.github.nabehhq.nabeh.api.PageRequest;
import io.github.nabehhq.nabeh.api.PaginationBudgetExceededException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.continuation.ContinuationIntentClassifier;
import io.github.nabehhq.nabeh.core.continuation.CursorTokenCodec;
import io.github.nabehhq.nabeh.core.continuation.InMemoryPaginationCursorStore;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.executor.ExecutionResult;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.history.ChatRecords.StoredTurn;
import io.github.nabehhq.nabeh.history.InMemoryChatHistoryStore;
import io.github.nabehhq.nabeh.history.NabehChatHistory;
import io.github.nabehhq.nabeh.pipeline.ContinuationService;
import io.github.nabehhq.nabeh.pipeline.DefaultNabehService;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.pipeline.StoredCursorSnapshot;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.web.SanitizedSchemaFactory;
import io.micrometer.observation.ObservationRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NabehMcpContinuationTest {

    private static final CallerScope ADA = new CallerScope("ada");

    private FakeService service;
    private InMemoryPaginationCursorStore cursorStore;
    private NabehMcpProperties properties;
    private NabehMcpTools tools;

    @BeforeEach
    void setUp() {
        service = new FakeService();
        cursorStore = new InMemoryPaginationCursorStore(100, Clock.systemUTC());
        properties = new NabehMcpProperties();
        McpCallerResolver resolver = mock(McpCallerResolver.class);
        when(resolver.resolve(any())).thenReturn(ADA);
        SemanticTable customers = new SemanticTable("customers", "Customers", List.of(), List.of(),
                List.of(new SemanticColumn("id", "integer", true, "ID", null, null, null)), List.of());
        SemanticModel model = new SemanticModel(1, "demo", "mysql", List.of(customers), List.of(), List.of(),
                new SemanticSettings(10, 100));
        tools = new NabehMcpTools(service, null, model, new SanitizedSchemaFactory(), resolver, properties, null, null,
                null, null, null, null, null, cursorStore);
    }

    @Test
    void askEnforcesQuestionAndCursorMutualExclusion() {
        assertThatThrownBy(() -> tools.ask("show customers", "v1.tok", null, null, null, null, null))
                .isInstanceOf(NabehException.class).extracting(e -> ((NabehException) e).getErrorCode())
                .isEqualTo("INVALID_REQUEST");
        assertThatThrownBy(() -> tools.ask(null, null, null, null, null, null, null)).isInstanceOf(NabehException.class)
                .extracting(e -> ((NabehException) e).getErrorCode()).isEqualTo("INVALID_REQUEST");
        assertThat(service.askCalls + service.pageCalls).isZero();
    }

    @Test
    void cursorFetchDelegatesAndRespectsIncludeSqlFalse() {
        properties.setIncludeSql(false);
        String cToken = CursorTokenCodec.encode("cur-1", 5, 5);
        service.nextResult = paginatedResult("cur-1", 5, 5, 3, false, 15);

        AskToolResult res = tools.ask(null, cToken, null, null, null, null, null);
        assertThat(service.pageCalls).isEqualTo(1);
        assertThat(service.lastPageRequest.cursor()).isEqualTo(cToken);
        assertThat(res.sql()).isNull();
        assertThat(res.offset()).isEqualTo(5);
        assertThat(res.limit()).isEqualTo(5);
        assertThat(res.hasMore()).isFalse();
    }

    @Test
    void byteCapPartialTruncationPreservesOriginalStrideAndSyncsCursorStore() {
        long now = System.currentTimeMillis();
        cursorStore.save(new PaginationCursorRecord("cur-stride", CursorTokenCodec.scopeKey(ADA), "conv-1", "Show rows",
                "SELECT id FROM customers LIMIT 5", "SELECT id FROM customers", "Rows", "en", 5, 0, 5, null, true,
                false, false, true, 0, now, now + 60_000), true);

        // Each serialized JSON row {"note":"aaaaaaaaaa"} is ~21 bytes; maxResultBytes=50 allows 2 rows cleanly.
        properties.setMaxResultBytes(50);
        service.nextResult = paginatedResult("cur-stride", 0, 5, 5, true, 12);

        AskToolResult res = tools.ask("Show rows", null, null, "conv-1", null, null, null);
        assertThat(res.rows()).hasSize(2);
        assertThat(res.truncated()).isTrue();
        assertThat(res.hasMore()).isTrue();
        var decoded = CursorTokenCodec.decode(res.nextCursor());
        assertThat(decoded.cursorId()).isEqualTo("cur-stride");
        assertThat(decoded.offset()).isEqualTo(2);
        assertThat(decoded.limit()).isEqualTo(5); // Original page stride preserved, not shrunk to 2!

        PaginationCursorRecord synced = cursorStore.findActive(CursorTokenCodec.scopeKey(ADA), "conv-1").orElseThrow();
        assertThat(synced.lastReturnedCount()).isEqualTo(2);
        assertThat(synced.hasMore()).isTrue();
    }

    @Test
    void zeroProgressByteCapPreventsInfiniteLoop() {
        properties.setMaxResultBytes(5); // First row exceeds 5 bytes
        service.nextResult = paginatedResult("cur-tiny", 0, 5, 3, true, 12);

        AskToolResult res = tools.ask("Show rows", null, null, null, null, null, null);
        assertThat(res.rows()).isEmpty();
        assertThat(res.hasMore()).isFalse();
        assertThat(res.nextCursor()).isNull();
        assertThat(res.continuationHint()).contains("max-result-bytes");
    }

    @Test
    void consecutivePageBudgetIsEnforcedAndMappedCleanly() {
        properties.getPagination().setMaxConsecutivePages(2);
        long now = System.currentTimeMillis();
        cursorStore.save(new PaginationCursorRecord("cur-budget", CursorTokenCodec.scopeKey(ADA), null, "Show rows",
                "SELECT id FROM customers LIMIT 5", "SELECT id FROM customers", "Rows", "en", 5, 5, 5, null, true,
                false, false, true, 2, now, now + 60_000), false);

        String tok = CursorTokenCodec.encode("cur-budget", 10, 5);
        assertThatThrownBy(() -> tools.ask(null, tok, null, null, null, null, null))
                .isInstanceOf(PaginationBudgetExceededException.class);

        McpErrorMapper mapper = new McpErrorMapper();
        assertThat(mapper.map(new PaginationBudgetExceededException("limit", 2)).getMessage())
                .contains("\"code\":\"PAGINATION_BUDGET_EXCEEDED\"").contains("\"retryable\":false")
                .contains("\"maxPages\":2");
        assertThat(mapper.map(new InvalidCursorException("bad")).getMessage()).contains("\"code\":\"INVALID_CURSOR\"")
                .contains("\"retryable\":false");
        assertThat(mapper.map(new CursorExpiredException("old")).getMessage()).contains("\"code\":\"CURSOR_EXPIRED\"")
                .contains("\"retryable\":false");
        assertThat(mapper.map(new NabehException("INVALID_REQUEST", "both")).getMessage())
                .contains("\"code\":\"INVALID_REQUEST\"").contains("\"retryable\":false");
    }

    @Test
    void maxRowsTruncatingCompletePageWithoutReportCursorLazilyMintsNextCursor() {
        service.nextResult = paginatedResult("ignored", 0, 5, 5, false, 10);

        AskToolResult res = tools.ask("Show rows", null, null, null, 2, null, null);
        assertThat(res.truncated()).isTrue();
        assertThat(res.rows()).hasSize(2);
        assertThat(res.hasMore()).isTrue();
        assertThat(res.nextCursor()).isNotBlank();

        CursorTokenCodec.DecodedCursor decoded = CursorTokenCodec.decode(res.nextCursor());
        assertThat(decoded.offset()).isEqualTo(2);
        PaginationCursorRecord minted = cursorStore.findById(CursorTokenCodec.scopeKey(ADA), decoded.cursorId())
                .orElseThrow();
        assertThat(minted.lastReturnedCount()).isEqualTo(2);
        assertThat(minted.hasMore()).isTrue();
    }

    @Test
    void byteCappedStatefulMcpAskSyncsClampedCountToBothCursorStoreAndChatHistory() throws Exception {
        SemanticTable customers = new SemanticTable("customers", "Customers", List.of(), List.of(),
                List.of(new SemanticColumn("id", "integer", true, "ID", null, null, null),
                        new SemanticColumn("note", "varchar", false, "Note", null, null, null)),
                List.of());
        SemanticModel model = new SemanticModel(1, "demo", "h2", List.of(customers), List.of(), List.of(),
                new SemanticSettings(5, 20));
        NabehProperties nabehProps = new NabehProperties();
        nabehProps.getQuery().setDefaultLimit(5);
        nabehProps.getQuery().setMaxRows(20);
        nabehProps.getAnswer().setEnabled(false);
        nabehProps.getChatHistory().setEnabled(true);
        nabehProps.getQuery().setCountOnTruncate(false);

        InMemoryPaginationCursorStore realCursorStore = new InMemoryPaginationCursorStore(100, Clock.systemUTC());
        InMemoryChatHistoryStore historyStore = new InMemoryChatHistoryStore();
        SqlGuard guard = new SqlGuard(model, 5, 20, Set.of());
        ReadOnlyQueryExecutor executor = mock(ReadOnlyQueryExecutor.class);
        when(executor.getDefaultMaxRows()).thenReturn(20);
        List<Map<String, Object>> fiveRows = new ArrayList<>();
        String payload = "a".repeat(12);
        for (int i = 0; i < 5; i++) {
            fiveRows.add(Map.of("note", payload));
        }
        ExecutionResult execResult = new ExecutionResult(List.of(new ColumnMeta("note", "varchar", 50, false)),
                fiveRows, 5, 100L, true);
        when(executor.execute(anyString(), anyInt(), anyInt(), anyLong(), anyBoolean(), any(QueryCancellation.class)))
                .thenReturn(execResult);
        when(executor.execute(anyString(), anyInt(), anyInt(), anyLong(), any(QueryCancellation.class)))
                .thenReturn(execResult);

        SqlPlanner planner = mock(SqlPlanner.class);
        when(planner.plan(any(), any(), any(QueryMode.class), any(), any(), any(), any())).thenReturn(
                new SqlPlanner.PlannedSql("SELECT note FROM customers ORDER BY id ASC LIMIT 5", "Customer notes", "en",
                        List.of(), 0, Map.of(Stage.GENERATE, 1L), null, false, false, null, null, true));

        ContinuationService contService = new ContinuationService(
                new ContinuationIntentClassifier(LanguagePacks.loadDefault(), model), realCursorStore, guard, null,
                executor, model, nabehProps, null, Clock.systemUTC());
        NabehChatHistory history = new NabehChatHistory(historyStore, nabehProps, null, null, ObservationRegistry.NOOP,
                contService);
        DefaultNabehService realService = DefaultNabehService
                .builder(mock(ChatModel.class), model, new SchemaPromptRenderer(), guard, executor, nabehProps)
                .planner(planner).chatHistory(history).continuationService(contService).build();

        McpCallerResolver resolver = mock(McpCallerResolver.class);
        when(resolver.resolve(any())).thenReturn(ADA);
        NabehMcpProperties mcpProps = new NabehMcpProperties();
        mcpProps.setMaxResultBytes(50);
        NabehMcpTools realTools = new NabehMcpTools(realService, null, model, new SanitizedSchemaFactory(), resolver,
                mcpProps, nabehProps, null, null, null, null, null, null, realCursorStore);

        try {
            AskToolResult res = realTools.ask("Show customer notes", null, null, "conv-mcp-sync", null, null, null);
            assertThat(res.rows()).hasSize(2);
            assertThat(res.truncated()).isTrue();
            assertThat(res.hasMore()).isTrue();

            PaginationCursorRecord active = realCursorStore.findActive(CursorTokenCodec.scopeKey(ADA), "conv-mcp-sync")
                    .orElseThrow();
            assertThat(active.lastReturnedCount()).isEqualTo(2);
            assertThat(active.hasMore()).isTrue();

            StoredTurn stored = historyStore.transcript(ADA, "conv-mcp-sync", 10, null).messages().get(0);
            assertThat(stored.rowCount()).isEqualTo(2);
            assertThat(stored.previewTruncated()).isTrue();
            StoredCursorSnapshot snap = contService.deserializeSnapshot(stored.paginationJson());
            assertThat(snap.lastReturnedCount()).isEqualTo(2);
            assertThat(snap.hasMore()).isTrue();
        } finally {
            history.close();
        }
    }

    private static QueryResult paginatedResult(String cursorId, int offset, int limit, int rowsCount, boolean hasMore,
            int noteLen) {
        List<Map<String, Object>> rows = new ArrayList<>();
        String payload = "a".repeat(noteLen);
        for (int i = 0; i < rowsCount; i++) {
            rows.add(Map.of("note", payload));
        }
        String nextCursor = hasMore ? CursorTokenCodec.encode(cursorId, offset + rowsCount, limit) : null;
        String prevCursor = offset > 0 ? CursorTokenCodec.encode(cursorId, Math.max(0, offset - limit), limit) : null;
        PageInfo page = new PageInfo(offset, limit, (offset / limit) + 1, hasMore, nextCursor, prevCursor, offset > 0,
                null, "Show rows", "SELECT id FROM customers LIMIT " + limit, false, null, false, false, null, null,
                null);
        return new QueryResult("SELECT id FROM customers LIMIT " + limit, "Rows", null, "en",
                List.of(new ColumnMeta("note", "varchar", 50, false)), rows, rowsCount, Map.of(Stage.EXECUTE, 2L),
                List.of()).withPagination(page);
    }

    private static final class FakeService implements NabehService {
        private int askCalls;
        private int pageCalls;
        private PageRequest lastPageRequest;
        private QueryResult nextResult;

        @Override
        public QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
                QueryCancellation cancellation) {
            askCalls++;
            return nextResult;
        }

        @Override
        public QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
                QueryCancellation cancellation, AskOrigin origin) {
            askCalls++;
            return nextResult;
        }

        @Override
        public QueryResult fetchPage(PageRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
                QueryCancellation cancellation, AskOrigin origin) {
            pageCalls++;
            lastPageRequest = request;
            return nextResult;
        }
    }
}
