package io.github.nabehhq.nabeh.history;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpServletRequest;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.BoundaryCode;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.ColumnMeta;
import io.github.nabehhq.nabeh.api.PageInfo;
import io.github.nabehhq.nabeh.api.PageRequest;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.audit.AuditDraft;
import io.github.nabehhq.nabeh.audit.InMemoryAskAudit;
import io.github.nabehhq.nabeh.core.cache.InMemoryNabehQueryCache;
import io.github.nabehhq.nabeh.core.continuation.ContinuationIntentClassifier;
import io.github.nabehhq.nabeh.core.continuation.CursorTokenCodec;
import io.github.nabehhq.nabeh.core.continuation.InMemoryPaginationCursorStore;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.DefaultExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.memory.InMemoryNabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.history.ChatRecords.StoredTurn;
import io.github.nabehhq.nabeh.persistence.JdbcPaginationCursorStore;
import io.github.nabehhq.nabeh.pipeline.ContinuationService;
import io.github.nabehhq.nabeh.pipeline.DefaultNabehService;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.pipeline.StoredCursorSnapshot;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.micrometer.observation.ObservationRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class NabehChatHistoryContinuationTest {

    private static final CallerScope ADA = new CallerScope("ada", "acme");

    @Test
    void jdbcHistoryFiltersSeedTurnsAndRestoresSnapshotOnContinueChat() throws Exception {
        JdbcDataSource ds = h2DataSource();
        JdbcChatHistoryStore store = new JdbcChatHistoryStore(ds);
        JdbcPaginationCursorStore cursorStore = new JdbcPaginationCursorStore(ds);
        verifyHistoryContinuationFlow(store, cursorStore);
    }

    @Test
    void inMemoryHistoryFiltersSeedTurnsAndRestoresSnapshotOnContinueChat() throws Exception {
        AtomicReference<Instant> tick = new AtomicReference<>(Instant.parse("2026-11-25T10:00:00Z"));
        Clock advancingClock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return tick.updateAndGet(t -> t.plusSeconds(1));
            }
        };
        InMemoryChatHistoryStore store = new InMemoryChatHistoryStore(advancingClock);
        InMemoryPaginationCursorStore cursorStore = new InMemoryPaginationCursorStore(100, Clock.systemUTC());
        verifyHistoryContinuationFlow(store, cursorStore);
    }

    private void verifyHistoryContinuationFlow(ChatHistoryStore store, PaginationCursorStore cursorStore)
            throws Exception {
        NabehProperties props = new NabehProperties();
        props.getChatHistory().setEnabled(true);
        SemanticModel model = model();
        ContinuationService continuationService = new ContinuationService(
                new ContinuationIntentClassifier(LanguagePacks.loadDefault(), model), cursorStore,
                new SqlGuard(model, 5, 100, Set.of()), null, new ReadOnlyQueryExecutor(h2DataSource()), model, props,
                null, Clock.systemUTC());
        InMemoryNabehConversationMemory memory = new InMemoryNabehConversationMemory(5, Duration.ofMinutes(30));
        NabehChatHistory history = new NabehChatHistory(store, props, memory, null, ObservationRegistry.NOOP,
                continuationService);
        try {
            Instant t1 = store.clock();
            StoredCursorSnapshot snap1 = new StoredCursorSnapshot("c-hist-1", "Show customers",
                    "SELECT id FROM customers ORDER BY customers.id ASC LIMIT 5",
                    "SELECT id FROM customers ORDER BY customers.id ASC", "Customers", "en", 5, 0, 0, 5, 1, 20L, true,
                    false, false, true, false, null, false, false, 0, null, 100, null);
            AuditDraft d1 = new AuditDraft(new AskRequest("Show customers", null, "conv-hist"), ADA, AskOrigin.REST);
            d1.notePlanned(new SqlPlanner.PlannedSql(snap1.rootSql(), "Customers", "en", List.of(), 0, Map.of(), null,
                    false, false, null, null, true));
            d1.noteRowCount(5);
            d1.succeed("First 5", Map.of(), List.of(), false);
            d1.notePaginationJson(continuationService.serializeSnapshot(snap1));
            QueryResult r1 = new QueryResult(snap1.rootSql(), "Customers", "First 5", "en",
                    List.of(new ColumnMeta("id", "INT", 10, false)), List.of(Map.of("id", 1)), 5, Map.of(), List.of());

            assertThat(history.recordAsk(d1, r1, t1)).isEqualTo("stored");
            Instant t2 = nextDistinctInstant(store, t1);

            StoredCursorSnapshot snap2 = new StoredCursorSnapshot("c-hist-2", "Show customers", snap1.rootSql(),
                    snap1.baseSql(), "Customers", "en", 5, 5, 5, 5, 2, 20L, true, false, false, true, true, "NEXT_PAGE",
                    false, false, 5, true, 100, null);
            AuditDraft d2 = new AuditDraft(new AskRequest("more", null, "conv-hist"), ADA, AskOrigin.REST);
            d2.noteContinuation(snap1.baseSql() + " LIMIT 5 OFFSET 5", "Customers", "en", 5, "Showing rows 6–10",
                    Map.of(Stage.EXECUTE, 4L), List.of(), continuationService.serializeSnapshot(snap2));
            QueryResult r2 = new QueryResult(d2.sql(), "Customers", "Showing rows 6–10", "en",
                    List.of(new ColumnMeta("id", "INT", 10, false)), List.of(Map.of("id", 6)), 5, Map.of(), List.of());

            assertThat(history.recordAsk(d2, r2, t2)).isEqualTo("stored");

            // seedTurns keeps ONLY non-continuation turns for LLM prompt memory
            assertThat(store.seedTurns(ADA, "conv-hist", 5)).extracting(StoredTurn::question)
                    .containsExactly("Show customers");

            // latestInContextTurn returns Turn 2 (continuation turn) with updated offset=5 snapshot
            StoredTurn latest = store.latestInContextTurn(ADA, "conv-hist").orElseThrow();
            assertThat(latest.continuation()).isTrue();
            assertThat(latest.paginationJson()).contains("\"currentOffset\":5");

            // Guardrail #3: wipe cursorStore (simulating TTL expiry / process restart), then continueChat restores
            String scopeKey = CursorTokenCodec.scopeKey(ADA);
            cursorStore.clearConversation(scopeKey, "conv-hist");
            assertThat(cursorStore.findActive(scopeKey, "conv-hist")).isEmpty();

            history.continueChat(ADA, "conv-hist", false);

            PaginationCursorRecord restored = cursorStore.findActive(scopeKey, "conv-hist").orElseThrow();
            assertThat(restored.currentOffset()).isEqualTo(5);
            assertThat(restored.lastReturnedCount()).isEqualTo(5);
            assertThat(restored.baseSql()).isEqualTo(snap1.baseSql());

            // no_context boundary notice must NOT create a ghost chat entry
            AuditDraft noContext = new AuditDraft(new AskRequest("more", null, "conv-ghost"), ADA, AskOrigin.REST);
            noContext.noteBoundaryNotice("", null, "en", "No active query", false, null);
            QueryResult ghostRes = new QueryResult("", null, "No active query", "en", List.of(), List.of(), 0, Map.of(),
                    List.of())
                            .withPagination(new PageInfo(0, 0, 1, false, null, null, true, "NEXT_PAGE", "more", null,
                                    false, null, false, false, true, 100, BoundaryCode.NO_ACTIVE_QUERY));
            assertThat(history.recordAsk(noContext, ghostRes, t1.plusSeconds(3))).isNull();
            assertThat(store.list(ADA, 10, null, null).chats()).extracting(c -> c.conversationId())
                    .doesNotContain("conv-ghost");

            // clearContext clears active cursor and prevents stale restoration
            nextDistinctInstant(store, t2);
            history.clearContext(ADA, "conv-hist");
            assertThat(cursorStore.findActive(scopeKey, "conv-hist")).isEmpty();
            assertThat(store.latestInContextTurn(ADA, "conv-hist")).isEmpty();

            assertThat(history.delete(ADA, "conv-hist")).isTrue();
        } finally {
            history.close();
        }
    }

    @Test
    void jdbcHistoryCoversInlinePagingPreviousReopenCasRaceLargeRatioIsolationAndBoundaryNotice() throws Exception {
        JdbcDataSource ds = h2DataSource();
        JdbcChatHistoryStore store = new JdbcChatHistoryStore(ds);
        JdbcPaginationCursorStore cursorStore = new JdbcPaginationCursorStore(ds);
        verifyFullContinuationHistoryMatrix(store, cursorStore, ds);
    }

    @Test
    void inMemoryHistoryCoversInlinePagingPreviousReopenCasRaceLargeRatioIsolationAndBoundaryNotice() throws Exception {
        AtomicReference<Instant> tick = new AtomicReference<>(Instant.parse("2026-11-25T10:00:00Z"));
        Clock advancingClock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return tick.updateAndGet(t -> t.plusSeconds(1));
            }
        };
        JdbcDataSource queryDs = h2DataSource();
        InMemoryChatHistoryStore store = new InMemoryChatHistoryStore(advancingClock);
        InMemoryPaginationCursorStore cursorStore = new InMemoryPaginationCursorStore(500, Clock.systemUTC());
        verifyFullContinuationHistoryMatrix(store, cursorStore, queryDs);
    }

    @SuppressWarnings("unchecked")
    private void verifyFullContinuationHistoryMatrix(ChatHistoryStore store, PaginationCursorStore cursorStore,
            JdbcDataSource ds) throws Exception {
        NabehProperties props = new NabehProperties();
        props.getQuery().setDefaultLimit(5);
        props.getQuery().setMaxRows(100);
        props.getChatHistory().setEnabled(true);
        props.getChatHistory().setPreviewRows(50);
        props.getAnswer().setEnabled(true);
        SemanticModel model = model();
        ReadOnlyQueryExecutor executor = new ReadOnlyQueryExecutor(ds, 5, 100, 2 * 1024 * 1024L);
        ContinuationService contService = new ContinuationService(
                new ContinuationIntentClassifier(LanguagePacks.loadDefault(), model), cursorStore,
                new SqlGuard(model, 5, 100, Set.of()), null, executor, model, props, null, Clock.systemUTC());
        InMemoryNabehConversationMemory memory = new InMemoryNabehConversationMemory(10, Duration.ofMinutes(30));
        NabehChatHistory history = new NabehChatHistory(store, props, memory, null, ObservationRegistry.NOOP,
                contService);
        ChatHistoryController controller = new ChatHistoryController(history, req -> ADA, props);
        JsonMapper json = JsonMapper.builder().build();
        ChatModel chatModel = prompt -> {
            String last = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (last.contains("Summarize")) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("Customers summary."))));
            }
            String sql = last.contains("all 50") ? "SELECT id FROM customers ORDER BY id ASC"
                    : "SELECT id FROM customers WHERE segment = 'VIP' ORDER BY id ASC";
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {"sql": "%s", "explanation": "Customers"}
                    ```
                    """.formatted(sql)))));
        };
        DefaultNabehService service = DefaultNabehService
                .builder(chatModel, model, new SchemaPromptRenderer(), new SqlGuard(model, 5, 100, Set.of()), executor,
                        props)
                .queryCache(new InMemoryNabehQueryCache(50, Duration.ofMinutes(10))).conversationMemory(memory)
                .explainPlanAnalyzer(new DefaultExplainPlanAnalyzer()).askAudit(new InMemoryAskAudit())
                .chatHistory(history).continuationService(contService).build();

        try {
            // 1. End-to-end inline paging -> < Previous -> reopen -> continue (12 VIP rows, LIMIT 5)
            QueryResult t1 = service.ask(new AskRequest("Show VIP customers", null, "conv-e2e"), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            assertThat(t1.rowCount()).isEqualTo(5);
            QueryResult p2 = service.fetchPage(new PageRequest(t1.pagination().nextCursor()), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            QueryResult p3 = service.fetchPage(new PageRequest(p2.pagination().nextCursor()), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            assertThat(p3.pagination().hasMore()).isFalse();
            // < Previous back to Page 1
            QueryResult backTo1 = service.fetchPage(new PageRequest(p2.pagination().prevCursor()), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            assertThat(backTo1.pagination().offset()).isZero();

            StoredTurn turn1Stored = store.transcript(ADA, "conv-e2e", 10, null).messages().get(0);
            assertThat(turn1Stored.rowCount()).isEqualTo(12);
            assertThat(turn1Stored.previewTruncated()).isTrue();
            StoredCursorSnapshot turn1Snap = contService.deserializeSnapshot(turn1Stored.paginationJson());
            assertThat(turn1Snap.currentOffset()).isEqualTo(10);
            assertThat(turn1Snap.hasMore()).isFalse();
            assertThat(turn1Snap.displayOffset()).isZero();

            Map<String, Object> transcript = controller.transcript("conv-e2e", 50, null, new MockHttpServletRequest());
            List<Map<String, Object>> msgs = (List<Map<String, Object>>) transcript.get("messages");
            Map<String, Object> msg1 = msgs.get(0);
            assertThat(msg1.get("totalRowCount")).isEqualTo(12L);
            assertThat(msg1.get("language")).isEqualTo("en");
            Map<String, Object> pag1 = (Map<String, Object>) msg1.get("pagination");
            assertThat(pag1.get("offset")).isEqualTo(0);
            assertThat(pag1.get("hasMore")).isEqualTo(false);

            String scopeKey = CursorTokenCodec.scopeKey(ADA);
            cursorStore.clearConversation(scopeKey, "conv-e2e");
            history.continueChat(ADA, "conv-e2e", false);
            PaginationCursorRecord restoredE2E = cursorStore.findActive(scopeKey, "conv-e2e").orElseThrow();
            assertThat(restoredE2E.currentOffset()).isEqualTo(10);
            assertThat(restoredE2E.hasMore()).isFalse();

            // 2. Concurrent recordPageAdvance integer-CAS race + stale version rejection
            StoredTurn preCas = store.transcript(ADA, "conv-e2e", 10, null).messages().get(0);
            String curIdCas = preCas.cursorId();
            assertThat(store.updateTurnPagination(ADA, "conv-e2e", preCas.messageId(), preCas.paginationVersion() + 99,
                    12, true, preCas.paginationJson())).isFalse();

            Instant casBase = nextDistinctInstant(store, preCas.createdAt());
            StoredCursorSnapshot casInitial = new StoredCursorSnapshot("c-cas", "Show customers",
                    "SELECT id FROM customers LIMIT 5", "SELECT id FROM customers", "Customers", "en", 5, 0, 0, 5, 1,
                    50L, true, false, false, true, false, null, false, false, 0, null, 100, null);
            store.append(ADA, "conv-cas", casBase,
                    new StoredTurn(null, "Show customers", "SUCCESS", casInitial.rootSql(), "Customers", "First 5",
                            null, null, 5, false, null, casBase, false, contService.serializeSnapshot(casInitial),
                            "c-cas", 0));

            PaginationCursorRecord casRec = new PaginationCursorRecord("c-cas", scopeKey, "conv-cas", "Show customers",
                    casInitial.rootSql(), casInitial.baseSql(), "Customers", "en", 5, 0, 5, 50L, true, false, false,
                    true, 0, System.currentTimeMillis(), System.currentTimeMillis() + 60_000);
            PageInfo lowPage = new PageInfo(5, 5, 2, true, null, null, true, "CURSOR", "Show customers",
                    casInitial.rootSql(), false, null, false, false, true, 100, null);
            PageInfo highPage = new PageInfo(25, 5, 6, true, null, null, true, "CURSOR", "Show customers",
                    casInitial.rootSql(), false, null, false, false, true, 100, null);

            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                CountDownLatch gate = new CountDownLatch(1);
                Callable<Void> lowTask = () -> {
                    gate.await();
                    history.recordPageAdvance(ADA, casRec, lowPage, 5, 50L);
                    return null;
                };
                Callable<Void> highTask = () -> {
                    gate.await();
                    history.recordPageAdvance(ADA, casRec, highPage, 5, 50L);
                    return null;
                };
                Future<Void> f1 = pool.submit(lowTask);
                Future<Void> f2 = pool.submit(highTask);
                gate.countDown();
                f1.get();
                f2.get();
            } finally {
                pool.shutdownNow();
            }
            StoredTurn postCas = store.transcript(ADA, "conv-cas", 10, null).messages().get(0);
            StoredCursorSnapshot postCasSnap = contService.deserializeSnapshot(postCas.paginationJson());
            assertThat(postCasSnap.currentOffset()).isEqualTo(25);
            assertThat(postCas.rowCount()).isEqualTo(30);
            assertThat(postCas.paginationVersion()).isGreaterThanOrEqualTo(1);
            assertThat(curIdCas).isNotBlank();

            // 3. Large row_count vs previewRows ratio (previewRows = 5, page across all 50 rows)
            props.getChatHistory().setPreviewRows(5);
            QueryResult bigT1 = service.ask(new AskRequest("Show all 50 customers", null, "conv-ratio"), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            String curCursor = bigT1.pagination().nextCursor();
            for (int page = 2; page <= 10; page++) {
                QueryResult next = service.fetchPage(new PageRequest(curCursor), ADA, e -> {
                }, QueryCancellation.noop(), AskOrigin.REST);
                curCursor = next.pagination().nextCursor();
            }
            StoredTurn ratioTurn = store.transcript(ADA, "conv-ratio", 10, null).messages().get(0);
            assertThat(ratioTurn.rowCount()).isEqualTo(50);
            assertThat(ratioTurn.previewTruncated()).isTrue();
            JsonNode previewNode = json.readTree(ratioTurn.previewJson());
            assertThat(previewNode.path("rows")).hasSize(5);

            // 4. Multi-turn cursorId isolation: Turn 1 (C1) -> Turn 2 "more" (C2) -> fetchPage(C1) updates Turn 1 only
            props.getChatHistory().setPreviewRows(50);
            QueryResult mt1 = service.ask(new AskRequest("Show VIP customers", null, "conv-iso"), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            String c1Id = CursorTokenCodec.decode(mt1.pagination().nextCursor()).cursorId();
            nextDistinctInstant(store, store.clock());
            QueryResult mt2 = service.ask(new AskRequest("more", null, "conv-iso"), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            String c2Id = CursorTokenCodec.decode(mt2.pagination().nextCursor()).cursorId();
            assertThat(c2Id).isNotEqualTo(c1Id);

            // Inline page on C1 to page 3 (offset 10, 2 rows -> rowCount = 12)
            QueryResult mt1P2 = service.fetchPage(new PageRequest(mt1.pagination().nextCursor()), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            service.fetchPage(new PageRequest(mt1P2.pagination().nextCursor()), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);

            List<StoredTurn> isoTurns = store.transcript(ADA, "conv-iso", 10, null).messages();
            assertThat(isoTurns).hasSize(2);
            assertThat(isoTurns.get(0).cursorId()).isEqualTo(c1Id);
            assertThat(isoTurns.get(0).rowCount()).isEqualTo(12);
            assertThat(isoTurns.get(1).cursorId()).isEqualTo(c2Id);
            assertThat(isoTurns.get(1).rowCount()).isEqualTo(5);

            cursorStore.clearConversation(scopeKey, "conv-iso");
            history.continueChat(ADA, "conv-iso", false);
            assertThat(cursorStore.findActive(scopeKey, "conv-iso")).get().extracting(PaginationCursorRecord::cursorId)
                    .isEqualTo(c2Id);

            // 5. BoundaryNotice parity & sql_text filtering (sql = null and sql = "")
            Instant bn1Time = nextDistinctInstant(store, isoTurns.get(1).createdAt());
            PageInfo bnPage = new PageInfo(5, 5, 2, false, null, null, true, "NEXT_PAGE", "Show VIP customers",
                    mt2.sql(), false, null, false, false, true, 100, BoundaryCode.EXHAUSTED);
            StoredCursorSnapshot bnSnap = StoredCursorSnapshot
                    .forBoundaryNotice(cursorStore.findActive(scopeKey, "conv-iso").orElseThrow(), bnPage);
            String bnJson = contService.serializeSnapshot(bnSnap);
            store.append(ADA, "conv-iso", bn1Time,
                    new StoredTurn(null, "more", "SUCCESS", null, null,
                            "All matching rows have already been displayed.", null, null, 0, false, null, bn1Time, true,
                            bnJson, null, 0));
            Instant bn2Time = nextDistinctInstant(store, bn1Time);
            store.append(ADA, "conv-iso", bn2Time,
                    new StoredTurn(null, "more", "SUCCESS", "", null, "All matching rows have already been displayed.",
                            null, null, 0, false, null, bn2Time, true, bnJson, null, 0));

            // latestInContextTurn skips both sql=null and sql="" boundary notices and returns Turn 2 (C2)
            assertThat(store.latestInContextTurn(ADA, "conv-iso")).get().extracting(StoredTurn::cursorId)
                    .isEqualTo(c2Id);

            Map<String, Object> isoTranscript = controller.transcript("conv-iso", 50, null,
                    new MockHttpServletRequest());
            List<Map<String, Object>> isoMsgs = (List<Map<String, Object>>) isoTranscript.get("messages");
            Map<String, Object> lastNotice = isoMsgs.get(isoMsgs.size() - 1);
            Map<String, Object> lastNoticePag = (Map<String, Object>) lastNotice.get("pagination");
            assertThat(lastNoticePag.get("continuation")).isEqualTo(true);
            assertThat(lastNoticePag.get("hasMore")).isEqualTo(false);

            // 6. Mid-offset continuation turn paged backward (< Previous) & forward to exhaustion syncs span + answer
            service.ask(new AskRequest("Show VIP customers", null, "conv-sync-prose"), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            QueryResult page2Turn = service.ask(new AskRequest("more", null, "conv-sync-prose"), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            assertThat(page2Turn.pagination().offset()).isEqualTo(5);
            assertThat(page2Turn.answer()).contains("Showing rows 6–10 of 12");

            // Click < Previous (rows 1–5) then Load next (rows 11–12, hasMore = false)
            service.fetchPage(new PageRequest(page2Turn.pagination().prevCursor()), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);
            service.fetchPage(new PageRequest(page2Turn.pagination().nextCursor()), ADA, e -> {
            }, QueryCancellation.noop(), AskOrigin.REST);

            List<StoredTurn> proseTurns = store.transcript(ADA, "conv-sync-prose", 10, null).messages();
            StoredTurn turn1Untouched = proseTurns.get(0);
            StoredTurn turn2Synced = proseTurns.get(1);
            assertThat(turn1Untouched.answer()).isEqualTo("Customers summary.");
            assertThat(turn2Synced.rowCount()).isEqualTo(12);
            assertThat(turn2Synced.previewTruncated()).isTrue();
            assertThat(turn2Synced.answer()).isEqualTo("Showing all 12 matching rows.");
            StoredCursorSnapshot syncedSnap = contService.deserializeSnapshot(turn2Synced.paginationJson());
            assertThat(syncedSnap.displayOffset()).isEqualTo(5);
            assertThat(syncedSnap.effectiveLoadedStartOffset()).isZero();
            assertThat(syncedSnap.currentOffset()).isEqualTo(10);
            assertThat(syncedSnap.hasMore()).isFalse();
        } finally {
            history.close();
        }
    }

    private static Instant nextDistinctInstant(ChatHistoryStore store, Instant after) throws InterruptedException {
        for (int i = 0; i < 20; i++) {
            Instant candidate = store.clock();
            if (candidate.isAfter(after)) {
                return candidate;
            }
            Thread.sleep(2);
        }
        return store.clock();
    }

    private static SemanticModel model() {
        SemanticTable table = new SemanticTable("customers", "Customers", List.of(), List.of(),
                List.of(new SemanticColumn("id", "integer", true, "ID", null, null, null),
                        new SemanticColumn("segment", "varchar", false, "Segment", null, null, null)),
                List.of());
        return new SemanticModel(1, "demo", "h2", List.of(table), List.of(), List.of(), new SemanticSettings(5, 100));
    }

    private static JdbcDataSource h2DataSource() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:hist_cont_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        new ResourceDatabasePopulator(new ClassPathResource("db/sql/008-chat-history.sql"),
                new ClassPathResource("db/sql/009-continuation-cursors.sql")).execute(ds);
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE IF NOT EXISTS customers (id INT PRIMARY KEY, segment VARCHAR(16))");
        for (int i = 1; i <= 50; i++) {
            String segment = i <= 12 ? "VIP" : "STD";
            jdbc.update("INSERT INTO customers (id, segment) VALUES (?, ?)", i, segment);
        }
        return ds;
    }
}
