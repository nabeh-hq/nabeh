package io.github.nabehhq.nabeh.pipeline;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerKeys;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.CursorExpiredException;
import io.github.nabehhq.nabeh.api.InvalidCursorException;
import io.github.nabehhq.nabeh.api.PageRequest;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.audit.InMemoryAskAudit;
import io.github.nabehhq.nabeh.core.cache.InMemoryNabehQueryCache;
import io.github.nabehhq.nabeh.core.continuation.ContinuationIntentClassifier;
import io.github.nabehhq.nabeh.core.continuation.CursorTokenCodec;
import io.github.nabehhq.nabeh.core.continuation.InMemoryPaginationCursorStore;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.executor.ExecutionResult;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.DefaultExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.memory.InMemoryNabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticModelLoader;
import io.github.nabehhq.nabeh.observe.NabehObservationFilter;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContinuationIntegrationTest {

    private static final String YAML = """
            nabeh-semantic-layer-version: 1
            catalog: test_retail
            dialect: h2
            tables:
              - name: orders
                description: "Orders"
                synonyms: ["purchases", "طلبات"]
                columns:
                  - name: order_id
                    type: integer
                    pk: true
                  - name: status
                    type: varchar
                  - name: total_amount
                    type: decimal
                    unit: EGP
            settings:
              defaultLimit: 5
              maxLimit: 20
            """;

    private SemanticModel semanticModel;
    private SchemaPromptRenderer promptRenderer;
    private SqlGuard sqlGuard;
    private ReadOnlyQueryExecutor executor;
    private NabehProperties properties;
    private InMemoryPaginationCursorStore cursorStore;
    private InMemoryNabehQueryCache queryCache;
    private InMemoryNabehConversationMemory memory;
    private InMemoryAskAudit audit;
    private SimpleMeterRegistry meters;
    private ContinuationService continuationService;

    @BeforeEach
    void setUp() throws Exception {
        semanticModel = new SemanticModelLoader().load(YAML);
        promptRenderer = new SchemaPromptRenderer();
        sqlGuard = new SqlGuard(semanticModel, 5, 20, Set.of());

        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:cont_int_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        try (Connection conn = ds.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute("DROP ALL OBJECTS");
            stmt.execute(
                    "CREATE TABLE orders (order_id INT PRIMARY KEY, status VARCHAR(20), total_amount DECIMAL(10,2))");
            for (int i = 1; i <= 14; i++) {
                String status = i <= 12 ? "PAID" : "NEW";
                stmt.execute("INSERT INTO orders VALUES (" + i + ", '" + status + "', " + (i * 10) + ".00)");
            }
        }

        executor = new ReadOnlyQueryExecutor(ds, 5, 20, 2 * 1024 * 1024L);
        properties = new NabehProperties();
        properties.getQuery().setDefaultLimit(5);
        properties.getQuery().setMaxRows(20);
        properties.getAnswer().setEnabled(true);

        cursorStore = new InMemoryPaginationCursorStore(100, Clock.systemUTC());
        queryCache = new InMemoryNabehQueryCache(50, Duration.ofMinutes(10));
        memory = new InMemoryNabehConversationMemory(5, Duration.ofMinutes(30));
        audit = new InMemoryAskAudit();
        meters = new SimpleMeterRegistry();

        ContinuationIntentClassifier classifier = new ContinuationIntentClassifier(LanguagePacks.loadDefault(),
                semanticModel);
        continuationService = new ContinuationService(classifier, cursorStore, sqlGuard,
                new DefaultExplainPlanAnalyzer(), executor, semanticModel, properties, meters, Clock.systemUTC());
    }

    @Test
    void turn1ProbeAndTypedContinuationLifecycleUseZeroLlmAndPreserveCacheAndMemory() {
        AtomicInteger totalLlmCalls = new AtomicInteger();
        DefaultNabehService service = buildService(paidOrdersModel(totalLlmCalls));

        QueryResult turn1 = service.ask(new AskRequest("Show paid orders", null, "conv-1"));
        int callsAfterTurn1 = totalLlmCalls.get();
        assertThat(callsAfterTurn1).isBetween(1, 2);
        assertThat(turn1.sql()).containsIgnoringCase("LIMIT 5").doesNotContain("LIMIT 6");
        assertThat(turn1.sql()).containsIgnoringCase("ORDER BY orders.order_id ASC");
        assertThat(turn1.rowCount()).isEqualTo(5);
        assertThat(turn1.pagination()).isNotNull();
        assertThat(turn1.pagination().hasMore()).isTrue();
        assertThat(turn1.pagination().offset()).isZero();
        assertThat(turn1.pagination().limit()).isEqualTo(5);
        assertThat(turn1.pagination().nextCursor()).isNotBlank();
        assertThat(turn1.pagination().prevCursor()).isNull();
        assertThat(turn1.pagination().rootQuestion()).isEqualTo("Show paid orders");

        int cacheBefore = (int) queryCache.size();

        // Turn 2: English "more" -> rows 6..10, 0 LLM calls, bilingual answer, memory/cache untouched
        QueryResult turn2 = service.ask(new AskRequest("more", null, "conv-1"));
        assertThat(totalLlmCalls.get()).isEqualTo(callsAfterTurn1);
        assertThat(turn2.rowCount()).isEqualTo(5);
        assertThat(turn2.pagination().offset()).isEqualTo(5);
        assertThat(turn2.pagination().hasMore()).isTrue();
        assertThat(turn2.pagination().continuation()).isTrue();
        assertThat(turn2.pagination().continuationAction()).isEqualTo("NEXT_PAGE");
        assertThat(turn2.answer()).contains("6–10");
        assertThat(queryCache.size()).isEqualTo(cacheBefore);
        assertThat(memory.getHistory(CallerKeys.conversation(CallerScope.HOST, "conv-1"))).hasSize(1);

        // Turn 3: Arabic NEXT_N "اعرض 2 أكثر" -> 2 rows (11..12), hasMore=false, Arabic summary
        QueryResult turn3 = service.ask(new AskRequest("اعرض 2 أكثر", null, "conv-1"));
        assertThat(totalLlmCalls.get()).isEqualTo(callsAfterTurn1);
        assertThat(turn3.rowCount()).isEqualTo(2);
        assertThat(turn3.pagination().hasMore()).isFalse();
        assertThat(turn3.pagination().continuationAction()).isEqualTo("NEXT_N");
        assertThat(turn3.answer()).contains("عرض آخر صفين").contains("11–12");

        // Turn 4: previous moves back by immutable defaultPageSize (5) from offset 10 to offset 5
        QueryResult turn4 = service.ask(new AskRequest("السابق", null, "conv-1"));
        assertThat(totalLlmCalls.get()).isEqualTo(callsAfterTurn1);
        assertThat(turn4.pagination().continuationAction()).isEqualTo("PREV_PAGE");
        assertThat(turn4.pagination().offset()).isEqualTo(5);

        // Turn 5: "page 1" jumps deterministically to offset 0
        QueryResult turn5 = service.ask(new AskRequest("page 1", null, "conv-1"));
        assertThat(totalLlmCalls.get()).isEqualTo(callsAfterTurn1);
        assertThat(turn5.pagination().continuationAction()).isEqualTo("GOTO_PAGE");
        assertThat(turn5.pagination().offset()).isZero();

        // Turn 6: "show all" fetches from row 1 up to interactive ceiling -> all 12 rows cleanly (hasMore=false)
        QueryResult turn6 = service.ask(new AskRequest("show all", null, "conv-1"));
        assertThat(totalLlmCalls.get()).isEqualTo(callsAfterTurn1);
        assertThat(turn6.pagination().continuationAction()).isEqualTo("SHOW_ALL");
        assertThat(turn6.pagination().offset()).isZero();
        assertThat(turn6.rowCount()).isEqualTo(12);
        assertThat(turn6.pagination().hasMore()).isFalse();
        assertThat(turn6.answer()).isEqualTo("Showing all 12 matching rows.");

        // Turn 7: "..." after exhaustion -> 0 rows, deterministic exhausted notice
        QueryResult turn7 = service.ask(new AskRequest("...", null, "conv-1"));
        assertThat(totalLlmCalls.get()).isEqualTo(callsAfterTurn1);
        assertThat(turn7.rows()).isEmpty();
        assertThat(turn7.pagination().hasMore()).isFalse();
        assertThat(turn7.answer()).contains("already been displayed");
    }

    @Test
    void turn1CompleteFitSkipsCountStarAndScalarOverwritesPriorActiveCursor() {
        AtomicInteger sqlCalls = new AtomicInteger();
        AtomicInteger totalCalls = new AtomicInteger();
        ChatModel model = prompt -> {
            totalCalls.incrementAndGet();
            String last = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (last.contains("Summarize")) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("Done."))));
            }
            int call = sqlCalls.incrementAndGet();
            String sql = switch (call) {
                case 1 -> "SELECT order_id, status FROM orders WHERE status = 'NEW'";
                case 2 -> "SELECT order_id, status FROM orders WHERE status = 'PAID'";
                default -> "SELECT COUNT(*) FROM orders WHERE status = 'PAID'";
            };
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {"sql": "%s", "explanation": "Orders", "answer": "Done"}
                    ```
                    """.formatted(sql)))));
        };
        DefaultNabehService service = buildService(model);

        // Complete fit (2 NEW rows <= defaultLimit 5) -> !hasMore skips COUNT(*), totalRowCount == null
        QueryResult newOrders = service.ask(new AskRequest("Show new orders", null, "conv-new"));
        assertThat(newOrders.rowCount()).isEqualTo(2);
        assertThat(newOrders.totalRowCount()).isNull();
        assertThat(newOrders.pagination().hasMore()).isFalse();

        // New conversation: Turn 1 hasMore=true, Turn 2 scalar COUNT(*) overwrites Turn 1 active cursor
        QueryResult paid = service.ask(new AskRequest("Show paid orders", null, "conv-stale"));
        assertThat(paid.pagination().hasMore()).isTrue();
        QueryResult scalar = service.ask(new AskRequest("How many paid orders?", null, "conv-stale"));
        assertThat(scalar.pagination().hasMore()).isFalse();

        int callsBeforeCont = totalCalls.get();
        QueryResult turn3 = service.ask(new AskRequest("more", null, "conv-stale"));
        assertThat(totalCalls.get()).isEqualTo(callsBeforeCont);
        assertThat(turn3.rows()).isEmpty();
        assertThat(turn3.answer()).contains("single summary value");
    }

    @Test
    void noContextTurn1ReturnsBoundaryNoticeWithoutIncrementingAskCounter() {
        AtomicInteger llmCalls = new AtomicInteger();
        DefaultNabehService service = buildService(paidOrdersModel(llmCalls));

        QueryResult res = service.ask(new AskRequest("المزيد", null, "conv-empty"));
        assertThat(llmCalls.get()).isZero();
        assertThat(res.sql()).isEmpty();
        assertThat(res.rows()).isEmpty();
        assertThat(res.answer()).contains("لا توجد نتائج استعلام سابقة");
        assertThat(meters.counter("nabeh.asks", "outcome", "success", "fastMode",
                String.valueOf(properties.getPipeline().isFastMode()), "language", "ar").count()).isZero();
        assertThat(meters.counter("nabeh.continuation.requests", "action", "next_page", "outcome", "no_context",
                "channel", "internal").count()).isEqualTo(1.0);
    }

    @Test
    void statelessFetchPageEnforcesScopeIsolationInvalidCursorAndMaxOffsetCap() {
        AtomicInteger totalLlmCalls = new AtomicInteger();
        DefaultNabehService service = buildService(paidOrdersModel(totalLlmCalls));
        CallerScope alice = new CallerScope("alice", "t1");
        CallerScope bob = new CallerScope("bob", "t1");

        // Stateless ask (conversationId == null) still issues nextCursor when hasMore=true
        QueryResult page1 = service.ask(new AskRequest("Show paid orders"), alice, event -> {
        }, QueryCancellation.noop());
        int callsAfterTurn1 = totalLlmCalls.get();
        assertThat(page1.pagination().nextCursor()).isNotBlank();

        QueryResult page2 = service.fetchPage(new PageRequest(page1.pagination().nextCursor()), alice, event -> {
        }, QueryCancellation.noop(), AskOrigin.REST);
        assertThat(totalLlmCalls.get()).isEqualTo(callsAfterTurn1);
        assertThat(page2.rowCount()).isEqualTo(5);
        assertThat(page2.pagination().offset()).isEqualTo(5);
        assertThat(page2.pagination().continuationAction()).isEqualTo("CURSOR");

        assertThatThrownBy(() -> service.fetchPage(new PageRequest(page1.pagination().nextCursor()), bob, event -> {
        }, QueryCancellation.noop(), AskOrigin.REST)).isInstanceOf(CursorExpiredException.class);

        assertThatThrownBy(() -> service.fetchPage(new PageRequest("not-a-valid-cursor"), alice, event -> {
        }, QueryCancellation.noop(), AskOrigin.REST)).isInstanceOf(InvalidCursorException.class);

        // Cap enforcement: maxOffset=10 means offset 5..9 succeeds with capReached=true & nextCursor=null
        properties.getContinuation().setMaxOffset(10);
        QueryResult capped = service.fetchPage(new PageRequest(page1.pagination().nextCursor()), alice, event -> {
        }, QueryCancellation.noop(), AskOrigin.REST);
        assertThat(capped.pagination().capReached()).isTrue();
        assertThat(capped.pagination().nextCursor()).isNull();
        assertThat(capped.pagination().reportRecommended()).isFalse(); // H2 dialect
    }

    @Test
    void stabilizedPagesAreDisjointAndBareNumbersRouteToPlanner() {
        AtomicInteger sqlLlmCalls = new AtomicInteger();
        AtomicInteger totalLlmCalls = new AtomicInteger();
        DefaultNabehService service = buildService(paidOrdersModel(totalLlmCalls, sqlLlmCalls));

        QueryResult p1 = service.ask(new AskRequest("Show paid orders", null, "conv-disjoint"));
        int callsAfterP1 = totalLlmCalls.get();
        QueryResult p2 = service.ask(new AskRequest("more", null, "conv-disjoint"));
        QueryResult p3 = service.ask(new AskRequest("more", null, "conv-disjoint"));

        Set<Object> seenIds = new HashSet<>();
        p1.rows().forEach(r -> seenIds.add(r.get("ORDER_ID")));
        p2.rows().forEach(r -> seenIds.add(r.get("ORDER_ID")));
        p3.rows().forEach(r -> seenIds.add(r.get("ORDER_ID")));
        assertThat(seenIds).hasSize(12);
        assertThat(totalLlmCalls.get()).isEqualTo(callsAfterP1);
        assertThat(sqlLlmCalls.get()).isEqualTo(1);

        // Guardrail #1: bare number / non-continuation noun routes to planner (calls LLM) instead of continuation
        service.ask(new AskRequest("50", null, "conv-disjoint"));
        assertThat(sqlLlmCalls.get()).isEqualTo(2);

        QueryResult explicitTop = service.ask(new AskRequest("Show top 4 paid orders", null, "conv-top"));
        assertThat(sqlLlmCalls.get()).isEqualTo(3);
        int callsBeforeAfterTop = totalLlmCalls.get();
        assertThat(explicitTop.pagination().explicitRowLimit()).isTrue();
        assertThat(explicitTop.rowCount()).isEqualTo(4);
        assertThat(explicitTop.pagination().hasMore()).isTrue();
        assertThat(explicitTop.pagination().nextCursor()).isNotBlank();
        assertThat(explicitTop.sql()).contains("LIMIT 4");

        // Turn 2 after explicit Top-N continues cleanly with 0 LLM calls
        QueryResult afterTop = service.ask(new AskRequest("more", null, "conv-top"));
        assertThat(sqlLlmCalls.get()).isEqualTo(3);
        assertThat(totalLlmCalls.get()).isEqualTo(callsBeforeAfterTop);
        assertThat(afterTop.rowCount()).isEqualTo(4);
    }

    @Test
    void explicitTopNAndOffsetProbingWorksWithoutOverwritingDefaultPageSize() {
        AtomicInteger totalCalls = new AtomicInteger();
        ChatModel offsetModel = prompt -> {
            totalCalls.incrementAndGet();
            String last = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (last.contains("Summarize")) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("Summary."))));
            }
            if (last.contains("offset")) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage(
                        """
                                ```json
                                {"sql": "SELECT order_id, status FROM orders WHERE status = 'PAID' ORDER BY order_id LIMIT 4 OFFSET 2", "explanation": "Offset page"}
                                ```
                                """))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(
                    """
                            ```json
                            {"sql": "SELECT order_id, status FROM orders WHERE status = 'PAID' ORDER BY order_id LIMIT 4", "explanation": "Top 4"}
                            ```
                            """))));
        };
        properties.getQuery().setCountOnTruncate(false);
        DefaultNabehService service = buildService(offsetModel);

        // Top-N with countOnTruncate=false still detects hasMore via N+1 probe and allows Turn 2 continuation
        QueryResult top4 = service.ask(new AskRequest("Show top 4 paid orders", null, "conv-topn"));
        assertThat(top4.rowCount()).isEqualTo(4);
        assertThat(top4.pagination().hasMore()).isTrue();
        assertThat(top4.totalRowCount()).isNull();
        int llmAfterTop4 = totalCalls.get();

        QueryResult nextAfterTop = service.ask(new AskRequest("more", null, "conv-topn"));
        assertThat(totalCalls.get()).isEqualTo(llmAfterTop4);
        assertThat(nextAfterTop.pagination().offset()).isEqualTo(4);
        assertThat(nextAfterTop.rowCount()).isEqualTo(4);
        assertThat(nextAfterTop.pagination().hasMore()).isTrue();

        // Turn 1 with explicit OFFSET 2 preserves offset=2 and prevCursor
        properties.getQuery().setCountOnTruncate(true);
        QueryResult offsetTurn1 = service.ask(new AskRequest("Show 4 paid orders with offset 2", null, "conv-off"));
        assertThat(offsetTurn1.rowCount()).isEqualTo(4);
        assertThat(offsetTurn1.pagination().offset()).isEqualTo(2);
        assertThat(offsetTurn1.pagination().prevCursor()).isNotBlank();
        assertThat(offsetTurn1.totalRowCount()).isEqualTo(12L);
        assertThat(offsetTurn1.rows().get(0).get("ORDER_ID")).isEqualTo(3);

        // NEXT_N returns PageInfo.limit=2 while keeping stored defaultPageSize=5 and cursor stride=5
        DefaultNabehService paged = buildService(paidOrdersModel(new AtomicInteger()));
        QueryResult baseP1 = paged.ask(new AskRequest("Show paid orders", null, "conv-immutable"));
        assertThat(baseP1.pagination().limit()).isEqualTo(5);
        QueryResult next2 = paged.ask(new AskRequest("next 2", null, "conv-immutable"));
        assertThat(next2.rowCount()).isEqualTo(2);
        assertThat(next2.pagination().limit()).isEqualTo(2);
        assertThat(CursorTokenCodec.decode(next2.pagination().nextCursor()).limit()).isEqualTo(5);
        PaginationCursorRecord afterNext2 = cursorStore
                .findActive(CursorTokenCodec.scopeKey(CallerScope.HOST), "conv-immutable").orElseThrow();
        assertThat(afterNext2.defaultPageSize()).isEqualTo(5);
        QueryResult afterMore = paged.ask(new AskRequest("more", null, "conv-immutable"));
        assertThat(afterMore.rowCount()).isEqualTo(5);

        // Active card fetchPage followed by typed "more" advances seamlessly to page 3 (rows 11..12), never duplicating
        // page 2
        QueryResult cardTurn1 = paged.ask(new AskRequest("Show paid orders", null, "conv-mix"));
        assertThat(cardTurn1.rowCount()).isEqualTo(5);
        QueryResult cardPage2 = paged.fetchPage(new PageRequest(cardTurn1.pagination().nextCursor()), CallerScope.HOST,
                e -> {
                }, QueryCancellation.noop(), AskOrigin.REST);
        assertThat(cardPage2.pagination().offset()).isEqualTo(5);
        assertThat(cardPage2.rowCount()).isEqualTo(5);
        QueryResult typedPage3 = paged.ask(new AskRequest("more", null, "conv-mix"));
        assertThat(typedPage3.pagination().offset()).isEqualTo(10);
        assertThat(typedPage3.rowCount()).isEqualTo(2);
        assertThat(typedPage3.pagination().hasMore()).isFalse();

        // "next 0" produces deterministic boundary notice with empty QueryResult.sql and null AskAudit.sqlText
        QueryResult nextZero = paged.ask(new AskRequest("next 0", null, "conv-mix"));
        assertThat(nextZero.sql()).isEmpty();
        assertThat(nextZero.rows()).isEmpty();
        assertThat(nextZero.answer()).contains("greater than zero");
        assertThat(audit.list().get(audit.list().size() - 1).sqlText()).isNull();

        // maxRows <= 0 must not truncate Turn 1 to 1 row
        properties.getQuery().setMaxRows(0);
        ChatModel top8Model = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage(
                """
                        ```json
                        {"sql": "SELECT order_id, status FROM orders WHERE status = 'PAID' ORDER BY order_id LIMIT 8", "explanation": "Top 8"}
                        ```
                        """))));
        QueryResult unbounded = buildService(top8Model)
                .ask(new AskRequest("Show top 8 paid orders", null, "conv-zero"));
        assertThat(unbounded.rowCount()).isEqualTo(8);
    }

    @Test
    void synthesizeAnswerStagesAndObservabilityWorkEndToEnd() {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationFilter(new NabehObservationFilter(false));
        List<Observation.Context> stoppedContexts = new ArrayList<>();
        registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                stoppedContexts.add(context);
            }
        });

        properties.getContinuation().setSynthesizeAnswer(true);
        ContinuationService observedCont = new ContinuationService(
                new ContinuationIntentClassifier(LanguagePacks.loadDefault(), semanticModel), cursorStore, sqlGuard,
                new DefaultExplainPlanAnalyzer(), executor, semanticModel, properties, meters, registry, null,
                Clock.systemUTC());

        AtomicInteger totalCalls = new AtomicInteger();
        AtomicInteger summarizeCalls = new AtomicInteger();
        ChatModel synthModel = prompt -> {
            totalCalls.incrementAndGet();
            String last = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (last.contains("Summarize")) {
                summarizeCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("Synthesized LLM page summary."))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(
                    """
                            ```json
                            {"sql": "SELECT order_id, status, total_amount FROM orders WHERE status = 'PAID'", "explanation": "Paid orders"}
                            ```
                            """))));
        };

        DefaultNabehService service = DefaultNabehService
                .builder(synthModel, semanticModel, promptRenderer, sqlGuard, executor, properties)
                .meterRegistry(meters).queryCache(queryCache).conversationMemory(memory)
                .explainPlanAnalyzer(new DefaultExplainPlanAnalyzer()).askAudit(audit).observationRegistry(registry)
                .continuationService(observedCont).build();

        QueryResult turn1 = service.ask(new AskRequest("Show paid orders", null, "conv-obs"), CallerScope.HOST, e -> {
        }, QueryCancellation.noop(), AskOrigin.REST);
        assertThat(summarizeCalls.get()).isEqualTo(1);
        stoppedContexts.clear();

        QueryResult turn2 = service.ask(new AskRequest("more", null, "conv-obs"), CallerScope.HOST, e -> {
        }, QueryCancellation.noop(), AskOrigin.REST);
        assertThat(summarizeCalls.get()).isEqualTo(2);
        assertThat(turn2.answer()).isEqualTo("Synthesized LLM page summary.");
        assertThat(turn2.stageTimings()).containsKeys(Stage.VALIDATE, Stage.EXPLAIN, Stage.EXECUTE, Stage.ANSWER);

        assertThat(meters
                .counter("nabeh.continuation.requests", "action", "next_page", "outcome", "success", "channel", "rest")
                .count()).isEqualTo(1.0);
        assertThat(meters.get("nabeh.stage.validate").timer().count()).isGreaterThanOrEqualTo(2);
        assertThat(meters.get("nabeh.stage.execute").timer().count()).isGreaterThanOrEqualTo(2);
        assertThat(meters.get("nabeh.stage.answer").timer().count()).isGreaterThanOrEqualTo(2);

        assertThat(stoppedContexts).anySatisfy(ctx -> {
            assertThat(ctx.getName()).isEqualTo("nabeh.ask");
            assertThat(ctx.getLowCardinalityKeyValue("continuation.action").getValue()).isEqualTo("next_page");
            assertThat(ctx.getLowCardinalityKeyValue("continuation.outcome").getValue()).isEqualTo("success");
        });

        // Expired cursor via REST fetchPage increments both continuation expired counter and nabeh.asks error counter
        String expiredCursor = CursorTokenCodec.encode("missing-id", 5, 5);
        assertThatThrownBy(() -> service.fetchPage(new PageRequest(expiredCursor), CallerScope.HOST, e -> {
        }, QueryCancellation.noop(), AskOrigin.REST)).isInstanceOf(CursorExpiredException.class);
        assertThat(meters
                .counter("nabeh.continuation.requests", "action", "page_fetch", "outcome", "expired", "channel", "rest")
                .count()).isEqualTo(1.0);
        assertThat(meters.counter("nabeh.asks", "outcome", "error", "error", "CursorExpiredException", "fastMode",
                String.valueOf(properties.getPipeline().isFastMode())).count()).isEqualTo(1.0);
        assertThat(turn1.rowCount()).isEqualTo(5);
    }

    @Test
    void showAllEdgeCasesGotoOutOfRangeAndPerTurnCursorIsolation() {
        AtomicInteger totalLlmCalls = new AtomicInteger();
        DefaultNabehService service = buildService(paidOrdersModel(totalLlmCalls));

        // 1. SHOW_ALL after inline fetchPage to exhaustion returns all rows from offset=0 with "Showing all N matching
        // rows."
        QueryResult turn1 = service.ask(new AskRequest("Show paid orders", null, "conv-showall"));
        int callsAfterTurn1 = totalLlmCalls.get();
        String c1 = CursorTokenCodec.decode(turn1.pagination().nextCursor()).cursorId();

        QueryResult page2 = service.fetchPage(new PageRequest(turn1.pagination().nextCursor()), CallerScope.HOST, e -> {
        }, QueryCancellation.noop(), AskOrigin.REST);
        QueryResult page3 = service.fetchPage(new PageRequest(page2.pagination().nextCursor()), CallerScope.HOST, e -> {
        }, QueryCancellation.noop(), AskOrigin.REST);
        assertThat(page3.pagination().hasMore()).isFalse();

        QueryResult showAllAfterExhaustion = service.ask(new AskRequest("show all", null, "conv-showall"));
        assertThat(totalLlmCalls.get()).isEqualTo(callsAfterTurn1);
        assertThat(showAllAfterExhaustion.pagination().continuationAction()).isEqualTo("SHOW_ALL");
        assertThat(showAllAfterExhaustion.pagination().offset()).isZero();
        assertThat(showAllAfterExhaustion.rowCount()).isEqualTo(12);
        assertThat(showAllAfterExhaustion.pagination().hasMore()).isFalse();
        assertThat(showAllAfterExhaustion.answer()).isEqualTo("Showing all 12 matching rows.");
        String c2 = CursorTokenCodec.decode(showAllAfterExhaustion.pagination().reportCursor() != null
                ? showAllAfterExhaustion.pagination().reportCursor()
                : CursorTokenCodec
                        .encode(cursorStore.findActive(CursorTokenCodec.scopeKey(CallerScope.HOST), "conv-showall")
                                .orElseThrow().cursorId(), 0, 5))
                .cursorId();
        assertThat(c2).isNotEqualTo(c1);

        // 2. SHOW_ALL on unpaged result (offset==0 && !hasMore) -> already been displayed
        QueryResult showAllAgainExhausted = service.ask(new AskRequest("show all", null, "conv-showall"));
        assertThat(showAllAgainExhausted.rows()).isEmpty();
        assertThat(showAllAgainExhausted.pagination().hasMore()).isFalse();
        assertThat(showAllAgainExhausted.answer()).contains("already been displayed");

        // 3. SHOW_ALL on 0-row Turn 1 -> "already been displayed" WITHOUT "All 0 matching rows..."
        ChatModel zeroRowModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {"sql": "SELECT order_id, status FROM orders WHERE status = 'NONE'", "explanation": "None"}
                ```
                """))));
        DefaultNabehService zeroService = buildService(zeroRowModel);
        QueryResult emptyTurn1 = zeroService.ask(new AskRequest("Show none orders", null, "conv-empty-rows"));
        assertThat(emptyTurn1.rowCount()).isZero();
        QueryResult showAllZero = zeroService.ask(new AskRequest("show all", null, "conv-empty-rows"));
        assertThat(showAllZero.answer()).contains("already been displayed").doesNotContain("All 0 matching rows");

        // 4. Repeated SHOW_ALL when dataset > maxRows: first returns 1..maxRows, second short-circuits with 0 DB calls
        properties.getQuery().setMaxRows(8);
        AtomicInteger dbExecutions = new AtomicInteger();
        ReadOnlyQueryExecutor countingExecutor = new ReadOnlyQueryExecutor(executorDataSource(), 5, 8,
                2 * 1024 * 1024L) {
            @Override
            public ExecutionResult execute(String sql, int timeoutSeconds, int maxRows, long maxBytes,
                    boolean probeHasMore, QueryCancellation cancellation) throws SQLException {
                dbExecutions.incrementAndGet();
                return super.execute(sql, timeoutSeconds, maxRows, maxBytes, probeHasMore, cancellation);
            }
        };
        ContinuationService cappedCont = new ContinuationService(
                new ContinuationIntentClassifier(LanguagePacks.loadDefault(), semanticModel), cursorStore,
                new SqlGuard(semanticModel, 5, 8, Set.of()), new DefaultExplainPlanAnalyzer(), countingExecutor,
                semanticModel, properties, meters, Clock.systemUTC());
        DefaultNabehService cappedService = DefaultNabehService
                .builder(paidOrdersModel(new AtomicInteger()), semanticModel, promptRenderer,
                        new SqlGuard(semanticModel, 5, 8, Set.of()), countingExecutor, properties)
                .meterRegistry(meters).queryCache(queryCache).conversationMemory(memory)
                .explainPlanAnalyzer(new DefaultExplainPlanAnalyzer()).askAudit(audit)
                .observationRegistry(ObservationRegistry.NOOP).continuationService(cappedCont).build();

        cappedService.ask(new AskRequest("Show paid orders", null, "conv-repeat-all"));
        QueryResult firstAll = cappedService.ask(new AskRequest("show all", null, "conv-repeat-all"));
        assertThat(firstAll.rowCount()).isEqualTo(8);
        assertThat(firstAll.pagination().hasMore()).isTrue();
        assertThat(firstAll.pagination().capReached()).isFalse();
        assertThat(firstAll.answer()).contains("8-row per-request limit");
        int execsBeforeRepeat = dbExecutions.get();

        List<StageEvent> repeatEvents = new ArrayList<>();
        QueryResult secondAll = cappedService.ask(new AskRequest("show all", null, "conv-repeat-all"), CallerScope.HOST,
                repeatEvents::add, QueryCancellation.noop());
        assertThat(dbExecutions.get()).isEqualTo(execsBeforeRepeat);
        assertThat(repeatEvents).noneMatch(e -> e.stage() == Stage.EXECUTE);
        assertThat(secondAll.rows()).isEmpty();
        assertThat(secondAll.pagination().continuationAction()).isEqualTo("SHOW_ALL");
        assertThat(secondAll.pagination().hasMore()).isFalse();
        assertThat(secondAll.answer()).contains("Rows 1–8 are already shown (8-row per-request limit)");

        // 4b. SHOW_ALL after inline paging past interactiveCeiling (8) to exhaustion (12 rows) short-circuits cleanly
        QueryResult nextAfterShowAll = cappedService.fetchPage(new PageRequest(firstAll.pagination().nextCursor()),
                CallerScope.HOST, e -> {
                }, QueryCancellation.noop(), AskOrigin.REST);
        assertThat(nextAfterShowAll.pagination().hasMore()).isFalse();
        int execsBeforeExhaustedAll = dbExecutions.get();
        QueryResult showAllPastCeilingExhausted = cappedService
                .ask(new AskRequest("show all", null, "conv-repeat-all"));
        assertThat(dbExecutions.get()).isEqualTo(execsBeforeExhaustedAll);
        assertThat(showAllPastCeilingExhausted.rows()).isEmpty();
        assertThat(showAllPastCeilingExhausted.answer()).contains("All 12 matching rows have already been displayed");

        // 5. GOTO_PAGE out-of-range includes available page count even when target offset exceeds maxOffset
        properties.getQuery().setMaxRows(20);
        properties.getContinuation().setMaxOffset(20);
        QueryResult p1ForGoto = service.ask(new AskRequest("Show paid orders", null, "conv-goto"));
        String gotoTurn1Cursor = CursorTokenCodec.decode(p1ForGoto.pagination().nextCursor()).cursorId();
        QueryResult outOfRange = service.ask(new AskRequest("page 5", null, "conv-goto"));
        assertThat(outOfRange.rows()).isEmpty();
        assertThat(outOfRange.pagination().continuationAction()).isEqualTo("GOTO_PAGE");
        assertThat(outOfRange.answer()).contains("3 pages available for 12 rows");
        QueryResult farOutOfRange = service.ask(new AskRequest("page 999", null, "conv-goto"));
        assertThat(farOutOfRange.rows()).isEmpty();
        assertThat(farOutOfRange.pagination().capReached()).isFalse();
        assertThat(farOutOfRange.answer()).contains("No results found on page 999 (3 pages available for 12 rows).");
        properties.getContinuation().setMaxOffset(10000);

        // 5b. Cross-language continuation updates stored cursor language to the resolved turn language
        service.ask(new AskRequest("أظهر الطلبات المدفوعة", null, "conv-bilingual"));
        QueryResult enShowAll = service.ask(new AskRequest("show all", null, "conv-bilingual"));
        assertThat(enShowAll.language()).isEqualTo("en");
        PaginationCursorRecord activeBilingual = cursorStore
                .findActive(CursorTokenCodec.scopeKey(CallerScope.HOST), "conv-bilingual").orElseThrow();
        assertThat(activeBilingual.language()).isEqualTo("en");

        // 6. Per-turn cursor isolation: PageServed mints a fresh cursorId while earlier cursor remains fetchable by ID
        QueryResult p2Turn = service.ask(new AskRequest("more", null, "conv-goto"));
        String p2Cursor = CursorTokenCodec.decode(p2Turn.pagination().nextCursor()).cursorId();
        assertThat(p2Cursor).isNotEqualTo(gotoTurn1Cursor);
        QueryResult fetchEarlierCard = service.fetchPage(new PageRequest(p1ForGoto.pagination().nextCursor()),
                CallerScope.HOST, e -> {
                }, QueryCancellation.noop(), AskOrigin.REST);
        assertThat(fetchEarlierCard.pagination().offset()).isEqualTo(5);
    }

    private DataSource executorDataSource() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:cont_int_rep_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        try (Connection conn = ds.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute(
                    "CREATE TABLE orders (order_id INT PRIMARY KEY, status VARCHAR(20), total_amount DECIMAL(10,2))");
            for (int i = 1; i <= 14; i++) {
                String status = i <= 12 ? "PAID" : "NEW";
                stmt.execute("INSERT INTO orders VALUES (" + i + ", '" + status + "', " + (i * 10) + ".00)");
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return ds;
    }

    private DefaultNabehService buildService(ChatModel model) {
        return DefaultNabehService.builder(model, semanticModel, promptRenderer, sqlGuard, executor, properties)
                .meterRegistry(meters).queryCache(queryCache).conversationMemory(memory)
                .explainPlanAnalyzer(new DefaultExplainPlanAnalyzer()).askAudit(audit)
                .observationRegistry(ObservationRegistry.NOOP).continuationService(continuationService).build();
    }

    private static ChatModel paidOrdersModel(AtomicInteger totalCalls) {
        return paidOrdersModel(totalCalls, new AtomicInteger());
    }

    private static ChatModel paidOrdersModel(AtomicInteger totalCalls, AtomicInteger sqlCalls) {
        return prompt -> {
            totalCalls.incrementAndGet();
            String last = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (last.contains("Summarize")) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("Paid orders summary."))));
            }
            sqlCalls.incrementAndGet();
            String sql = last.contains("top 4")
                    ? "SELECT order_id, status, total_amount FROM orders WHERE status = 'PAID' LIMIT 4"
                    : "SELECT order_id, status, total_amount FROM orders WHERE status = 'PAID'";
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {"sql": "%s", "explanation": "Paid orders"}
                    ```
                    """.formatted(sql)))));
        };
    }
}
