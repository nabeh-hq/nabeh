package io.github.nabehhq.nabeh.pipeline;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerKeys;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.InvalidSqlException;
import io.github.nabehhq.nabeh.api.LlmUnavailableException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryExecutionFailedException;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.QuestionRejectedException;
import io.github.nabehhq.nabeh.api.SqlRunRequest;
import io.github.nabehhq.nabeh.api.SqlRunResult;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.api.StageEventType;
import io.github.nabehhq.nabeh.api.TooManyConcurrentQueriesException;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.cache.CachedSql;
import io.github.nabehhq.nabeh.core.cache.InMemoryNabehQueryCache;
import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import io.github.nabehhq.nabeh.core.cache.QuestionEmbedder;
import io.github.nabehhq.nabeh.core.cache.SemanticNabehQueryCache;
import io.github.nabehhq.nabeh.core.executor.ExecutionResult;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.DefaultExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.ExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.core.memory.ConversationTurn;
import io.github.nabehhq.nabeh.core.memory.InMemoryNabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticModelLoader;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinkResult;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaPromptSelection;
import io.github.nabehhq.nabeh.core.semantic.linking.SelectionMode;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.RunSql;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DefaultNabehServiceTest {

    private SemanticModel semanticModel;
    private SchemaPromptRenderer promptRenderer;
    private SqlGuard sqlGuard;
    private ReadOnlyQueryExecutor executor;
    private NabehProperties properties;
    private JdbcDataSource dataSource;

    private static final String YAML = """
            nabeh-semantic-layer-version: 1
            catalog: test_retail
            dialect: h2
            tables:
              - name: orders
                description: "Orders"
                synonyms: ["purchases", "sales", "طلبات"]
                columns:
                  - name: order_id
                    type: integer
                    pk: true
                  - name: status
                    type: varchar
                  - name: total_amount
                    type: decimal
                    unit: EGP
                  - name: shipping_city
                    type: varchar
                    samples: ["Cairo", "Alexandria"]
            businessTerms:
              - term: "revenue"
                synonyms: ["sales volume", "إيرادات"]
                definition: "SUM(total_amount) for PAID orders"
            settings:
              defaultLimit: 10
              maxLimit: 100
            """;

    @BeforeEach
    void setUp() throws Exception {
        semanticModel = new SemanticModelLoader().load(YAML);
        promptRenderer = new SchemaPromptRenderer();
        sqlGuard = new SqlGuard(semanticModel);

        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:pipeline_test;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");

        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute("DROP ALL OBJECTS");
            stmt.execute(
                    "CREATE TABLE orders (order_id INT PRIMARY KEY, status VARCHAR(20), total_amount DECIMAL(10,2), shipping_city VARCHAR(50))");
            stmt.execute("INSERT INTO orders VALUES (1, 'PAID', 150.00, 'Cairo')");
            stmt.execute("INSERT INTO orders VALUES (2, 'PAID', 250.00, 'Alexandria')");
            stmt.execute("INSERT INTO orders VALUES (3, 'NEW', 50.00, 'Cairo')");
        }

        executor = new ReadOnlyQueryExecutor(dataSource);
        properties = new NabehProperties();
    }

    @Test
    void successfulAskReturnsQueryResult() {
        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Summarize")) {
                return new ChatResponse(
                        List.of(new Generation(new AssistantMessage("Total paid orders in Cairo is 150 EGP."))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(
                    """
                            ```json
                            {
                              "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID' AND shipping_city = 'Cairo'",
                              "explanation": "Filters paid orders in Cairo"
                            }
                            ```
                            """))));
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        List<StageEvent> events = new ArrayList<>();
        QueryResult result = service.ask(new AskRequest("What are the paid orders in Cairo?"), events::add);

        assertThat(result.sql()).containsIgnoringCase("SELECT order_id, total_amount FROM orders");
        assertThat(result.sql()).containsIgnoringCase("LIMIT 10"); // Injected default limit!
        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.rows().get(0)).containsEntry("TOTAL_AMOUNT", new BigDecimal("150.00"));
        assertThat(result.answer()).isEqualTo("Total paid orders in Cairo is 150 EGP.");
        assertThat(result.language()).isEqualTo("en");
        assertThat(events).isNotEmpty();
    }

    @Test
    void selfRepairLoopCorrectsInitialViolation() {
        AtomicInteger callCount = new AtomicInteger();
        ChatModel fakeModel = prompt -> {
            int count = callCount.incrementAndGet();
            if (count == 1) {
                // First call: returns SQL referencing forbidden/undeclared table
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```sql
                        SELECT * FROM secret_table
                        ```
                        """))));
            } else {
                // Second call (repair): corrected SQL
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```sql
                        SELECT order_id, total_amount FROM orders WHERE status = 'PAID'
                        ```
                        """))));
            }
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        List<StageEvent> events = new ArrayList<>();
        QueryResult result = service.ask(new AskRequest("Show paid orders"), events::add);

        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(callCount.get()).isGreaterThanOrEqualTo(2);
        assertThat(events).anyMatch(e -> e.message().contains("self-repair"));
    }

    @Test
    void concurrencyLimitRejectsExceedingQueries() {
        properties.getQuery().setMaxConcurrentQueries(0); // Semaphore capacity 0 to simulate full pool

        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        assertThatThrownBy(() -> service.ask("What is total sales?"))
                .isInstanceOf(TooManyConcurrentQueriesException.class);
    }

    @Test
    void runSql_executesWithProbeLimitAndReturnsTheExecutedSql() {
        properties.getRunSql().setMaxRows(10);
        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, executor, properties);

        SqlRunResult result = service.runSql("SELECT order_id FROM orders");

        assertThat(result.dryRun()).isFalse();
        assertThat(result.sql()).containsIgnoringCase("LIMIT 11");
        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.rows()).hasSize(3);
    }

    @Test
    void runSql_overCapFailsInsteadOfTruncating() {
        properties.getRunSql().setMaxRows(2);
        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, executor, properties);

        assertThatThrownBy(() -> service.runSql("SELECT order_id FROM orders")).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "TOO_MANY_ROWS")
                .satisfies(ex -> assertThat(((NabehException) ex).getDetails()).containsEntry("maxRows", 2));
    }

    @Test
    void runSql_explicitLimitBelowCapSkipsTheProbe() {
        properties.getRunSql().setMaxRows(10);
        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, executor, properties);

        SqlRunResult result = service.runSql("SELECT order_id FROM orders LIMIT 2");

        assertThat(result.sql()).containsIgnoringCase("LIMIT 2");
        assertThat(result.sql()).doesNotContainIgnoringCase("LIMIT 11");
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.warnings()).noneMatch(warning -> warning.contains("probe"));
    }

    @Test
    void runSql_explicitLimitAboveCapIsRejectedByTheGuard() {
        properties.getRunSql().setMaxRows(2);
        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, executor, properties);

        assertThatThrownBy(() -> service.runSql("SELECT order_id FROM orders LIMIT 5"))
                .isInstanceOf(NabehException.class).hasFieldOrPropertyWithValue("errorCode", "LIMIT_EXCEEDS_CAP");
    }

    @Test
    void runSql_countCheckAlwaysRejectsBeforeFetchingRows() {
        properties.getRunSql().setMaxRows(2);
        properties.getRunSql().setCountCheck(RunSql.CountCheck.ALWAYS);
        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, executor, properties);

        assertThatThrownBy(() -> service.runSql("SELECT order_id FROM orders")).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "TOO_MANY_ROWS")
                .satisfies(ex -> assertThat(((NabehException) ex).getDetails()).containsEntry("maxRows", 2));
    }

    @Test
    void runSql_dryRunValidatesWithoutExecuting() throws SQLException {
        ReadOnlyQueryExecutor executorSpy = Mockito.spy(executor);
        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, executorSpy, properties);

        SqlRunResult result = service.runSql(new SqlRunRequest("SELECT order_id FROM orders", true), CallerScope.HOST,
                event -> {
                }, QueryCancellation.noop());

        assertThat(result.dryRun()).isTrue();
        assertThat(result.rows()).isEmpty();
        Mockito.verify(executorSpy, Mockito.never()).execute(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt(),
                ArgumentMatchers.anyInt(), ArgumentMatchers.anyLong(), ArgumentMatchers.any());
    }

    @Test
    void runSql_disabledKillSwitchFailsClosed() {
        properties.getRunSql().setEnabled(false);
        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, executor, properties);

        assertThatThrownBy(() -> service.runSql("SELECT order_id FROM orders")).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "RUN_SQL_DISABLED");
    }

    @Test
    void runSql_executionFailureUsesQueryExecutionFailedAndRetryability() throws SQLException {
        properties.getQuery().setExplainCheckEnabled(false);
        ReadOnlyQueryExecutor failingExecutor = Mockito.mock(ReadOnlyQueryExecutor.class);
        Mockito.when(failingExecutor.execute(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt(),
                ArgumentMatchers.anyInt(), ArgumentMatchers.anyLong(), ArgumentMatchers.any()))
                .thenThrow(new SQLTransientException("connection reset"));

        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, failingExecutor, properties);

        assertThatThrownBy(() -> service.runSql("SELECT order_id FROM orders"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasFieldOrPropertyWithValue("errorCode", "QUERY_EXECUTION_FAILED")
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).isRetryable()).isTrue());
    }

    @Test
    void runSql_plainSqlExceptionFailsSafeAsNotRetryable() throws SQLException {
        properties.getQuery().setExplainCheckEnabled(false);
        ReadOnlyQueryExecutor failingExecutor = Mockito.mock(ReadOnlyQueryExecutor.class);
        Mockito.when(failingExecutor.execute(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt(),
                ArgumentMatchers.anyInt(), ArgumentMatchers.anyLong(), ArgumentMatchers.any()))
                .thenThrow(new SQLException("unknown column"));

        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, failingExecutor, properties);

        assertThatThrownBy(() -> service.runSql("SELECT order_id FROM orders"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasFieldOrPropertyWithValue("errorCode", "QUERY_EXECUTION_FAILED")
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).isRetryable()).isFalse());
    }

    @Test
    void runSql_cancelledExecutionUsesQueryCancelled() throws SQLException {
        properties.getQuery().setExplainCheckEnabled(false);
        ReadOnlyQueryExecutor failingExecutor = Mockito.mock(ReadOnlyQueryExecutor.class);
        Mockito.when(failingExecutor.execute(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt(),
                ArgumentMatchers.anyInt(), ArgumentMatchers.anyLong(), ArgumentMatchers.any()))
                .thenThrow(new SQLException("query interrupted"));
        QueryCancellation cancelled = new QueryCancellation() {
            @Override
            public boolean isCancelled() {
                return true;
            }

            @Override
            public void cancel() {
                // already cancelled
            }
        };

        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, failingExecutor, properties);

        assertThatThrownBy(
                () -> service.runSql(new SqlRunRequest("SELECT order_id FROM orders"), CallerScope.HOST, event -> {
                }, cancelled)).isInstanceOf(NabehException.class).hasFieldOrPropertyWithValue("errorCode",
                        "QUERY_CANCELLED");
    }

    @Test
    void runSql_recordsGuardRejectedMetricForBlankAndOversizedSql() {
        properties.getRunSql().setMaxSqlChars(10);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, executor, properties, registry);

        assertThatThrownBy(() -> service.runSql("   ")).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_SQL");
        assertThatThrownBy(() -> service.runSql("SELECT order_id FROM orders")).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "SQL_TOO_LONG");

        assertThat(registry.find("nabeh.runsql").tag("outcome", "guard_rejected").counter().count()).isEqualTo(2.0);
    }

    @Test
    void runSql_autoEstimateAboveCapRejectsBeforeExecution() throws SQLException {
        properties.getRunSql().setMaxRows(10);
        ReadOnlyQueryExecutor mockExecutor = Mockito.mock(ReadOnlyQueryExecutor.class);
        Mockito.when(mockExecutor.getDataSource()).thenReturn(dataSource);
        ExplainPlanAnalyzer analyzer = Mockito.mock(ExplainPlanAnalyzer.class);
        Mockito.when(analyzer.analyze(ArgumentMatchers.any(), ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(), ArgumentMatchers.anyLong()))
                .thenReturn(ExplainPlanAnalyzer.ExplainAnalysis.ok(5_000L, "plan", List.of()));
        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, mockExecutor, properties, new SqlCandidateExtractor(), null, null, null,
                analyzer);

        assertThatThrownBy(() -> service.runSql("SELECT order_id FROM orders")).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "TOO_MANY_ROWS")
                .satisfies(ex -> assertThat(((NabehException) ex).getDetails()).containsEntry("estimatedRows", 5_000L)
                        .containsEntry("maxRows", 10));
        Mockito.verify(mockExecutor, Mockito.never()).execute(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt(),
                ArgumentMatchers.anyInt(), ArgumentMatchers.anyLong(), ArgumentMatchers.any());
    }

    @Test
    void runSql_releasesTheConcurrencySlotAfterAFailure() {
        properties.getRunSql().setMaxRows(2);
        properties.getQuery().setMaxConcurrentQueries(1);
        DefaultNabehService service = new DefaultNabehService(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), semanticModel,
                promptRenderer, sqlGuard, executor, properties);

        assertThatThrownBy(() -> service.runSql("SELECT order_id FROM orders")).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "TOO_MANY_ROWS");

        SqlRunResult second = service.runSql("SELECT order_id FROM orders LIMIT 2");
        assertThat(second.rowCount()).isEqualTo(2);
    }

    @Test
    void ask_synthesizeAnswerFalseSkipsTheAnswerStage() {
        AtomicInteger summarizeCalls = new AtomicInteger();
        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Summarize")) {
                summarizeCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("summary"))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {"sql": "SELECT order_id FROM orders", "explanation": "test"}
                    ```
                    """))));
        };
        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("Show all orders", null, null, true, Boolean.FALSE, null));

        assertThat(result.answer()).isNull();
        assertThat(summarizeCalls).hasValue(0);
    }

    @Test
    void metricsRecordedWhenMeterRegistryProvided() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id, total_amount FROM orders",
                  "explanation": "All orders"
                }
                ```
                """))));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, registry);

        QueryResult result = service.ask(new AskRequest("Show all orders"));
        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(registry.find("nabeh.asks").counter()).isNotNull();
        assertThat(registry.find("nabeh.asks").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("nabeh.stage.generate").timer()).isNotNull();
    }

    private void insertMoreOrders(int upTo) throws SQLException {
        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            for (int i = 4; i <= upTo; i++) {
                stmt.execute("INSERT INTO orders VALUES (" + i + ", 'PAID', 10.00, 'Cairo')");
            }
        }
    }

    private ChatModel capturingModel(AtomicReference<String> summaryPrompt, String sql) {
        return prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Summarize")) {
                summaryPrompt.set(userMsg);
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
            return new ChatResponse(List.of(new Generation(
                    new AssistantMessage("```json\n{\"sql\": \"" + sql + "\", \"explanation\": \"e\"}\n```"))));
        };
    }

    @Test
    void truncatedResultReportsTheRealTotalToTheAnswerAndResult() throws SQLException {
        insertMoreOrders(12); // default limit is 10, so 12 rows are truncated to 10
        AtomicReference<String> summaryPrompt = new AtomicReference<>();
        DefaultNabehService service = new DefaultNabehService(
                capturingModel(summaryPrompt, "SELECT order_id FROM orders"), semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("list all orders"));

        assertThat(result.rowCount()).isEqualTo(10);
        assertThat(result.totalRowCount()).isEqualTo(12L);
        assertThat(result.warnings()).anyMatch(w -> w.contains("10 of 12"));
        assertThat(summaryPrompt.get()).contains("Total rows: 12").doesNotContain("Total rows: 10");
    }

    @Test
    void truncatedResultWithCountDisabledDoesNotClaimATotal() throws SQLException {
        insertMoreOrders(12);
        properties.getQuery().setCountOnTruncate(false);
        AtomicReference<String> summaryPrompt = new AtomicReference<>();
        DefaultNabehService service = new DefaultNabehService(
                capturingModel(summaryPrompt, "SELECT order_id FROM orders"), semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("list all orders"));

        assertThat(result.rowCount()).isEqualTo(10);
        assertThat(result.totalRowCount()).isNull();
        assertThat(result.warnings()).anyMatch(w -> w.contains("more rows may exist"));
        assertThat(summaryPrompt.get()).contains("Rows returned: 10").doesNotContain("Total rows");
    }

    @Test
    void completeResultHasNoTotalOrTruncationWarning() {
        AtomicReference<String> summaryPrompt = new AtomicReference<>();
        DefaultNabehService service = new DefaultNabehService(
                capturingModel(summaryPrompt, "SELECT order_id FROM orders"), semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("list all orders"));

        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.totalRowCount()).isNull();
        assertThat(result.warnings()).noneMatch(w -> w.contains("rows"));
    }

    @Test
    void arabicQuestionEnforcesDataValuesNotTranslatedInAnswerPrompt() {
        AtomicReference<String> capturedUserPrompt = new AtomicReference<>();
        AtomicReference<String> capturedSystemPrompt = new AtomicReference<>();

        ChatModel fakeModel = prompt -> {
            for (var message : prompt.getInstructions()) {
                if (message instanceof SystemMessage sm) {
                    capturedSystemPrompt.set(sm.getText());
                } else if (message instanceof UserMessage um && um.getText().contains("Summarize")) {
                    capturedUserPrompt.set(um.getText());
                    return new ChatResponse(List
                            .of(new Generation(new AssistantMessage("إجمالي الطلبات المدفوعة في Cairo هو 150.00."))));
                }
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(
                    """
                            ```json
                            {
                              "sql": "SELECT order_id, total_amount, shipping_city FROM orders WHERE status = 'PAID' AND shipping_city = 'Cairo'",
                              "explanation": "طلبات مدفوعة في القاهرة"
                            }
                            ```
                            """))));
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("ما هي الطلبات المدفوعة في القاهرة؟"));

        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.answer()).isEqualTo("إجمالي الطلبات المدفوعة في Cairo هو 150.00.");

        // Verify the prompt sent to the LLM explicitly enforces NOT translating database values into Arabic
        assertThat(capturedUserPrompt.get()).isNotNull().contains("Arabic").contains("DO NOT TRANSLATE")
                .contains("verbatim");

        assertThat(capturedSystemPrompt.get()).isNotNull().containsIgnoringCase("database values");
    }

    @Test
    void answerStripsThinkingTags() {
        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Summarize")) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage(
                        "<think>Deep reasoning about rows</think>Total paid orders is 150 EGP."))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                      "explanation": "Paid orders"
                    }
                    ```
                    """))));
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("Show paid orders"));
        assertThat(result.answer()).isEqualTo("Total paid orders is 150 EGP.");
    }

    @Test
    void stage1_nonFastMode_invokesInterpretationStage() {
        properties.getPipeline().setFastMode(false);
        AtomicBoolean interpretationCalled = new AtomicBoolean();

        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Normalize the following")) {
                interpretationCalled.set(true);
                return new ChatResponse(List.of(new Generation(new AssistantMessage("Show paid orders in Cairo"))));
            }
            if (userMsg.contains("Summarize")) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("1 paid order in Cairo"))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(
                    """
                            ```json
                            {
                              "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID' AND shipping_city = 'Cairo'",
                              "explanation": "Normalized paid orders"
                            }
                            ```
                            """))));
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        List<StageEvent> events = new ArrayList<>();
        QueryResult result = service.ask(new AskRequest("طلبات مدفوعة بالقاهرة"), events::add);

        assertThat(interpretationCalled.get()).isTrue();
        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(events).anyMatch(e -> e.stage() == Stage.INTERPRET && e.type() == StageEventType.STARTED);
        assertThat(events).anyMatch(e -> e.stage() == Stage.INTERPRET && e.type() == StageEventType.COMPLETED);
    }

    @Test
    void stage2_planHints_matchesTableAndBusinessTermSynonyms() {
        AtomicReference<String> capturedGenPrompt = new AtomicReference<>();

        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("<user_question>")) {
                capturedGenPrompt.set(userMsg);
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT SUM(total_amount) FROM orders WHERE status = 'PAID'",
                      "explanation": "Total revenue"
                    }
                    ```
                    """))));
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        List<StageEvent> events = new ArrayList<>();
        // "طلبات" matches orders synonym, "إيرادات" matches revenue term synonym
        QueryResult result = service.ask(new AskRequest("ما هي إيرادات طلبات اليوم؟"), events::add);

        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(capturedGenPrompt.get()).contains("Relevant table: `orders`")
                .contains("Applicable business term: **revenue**");

        assertThat(events).anyMatch(e -> e.stage() == Stage.PLAN && e.type() == StageEventType.COMPLETED);
    }

    @Test
    void stage4_selfRepair_failsWhenMaxRepairAttemptsExceeded() {
        properties.getQuery().setMaxRepairAttempts(2);

        // Always returns invalid table
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT * FROM forbidden_secret_table",
                  "explanation": "Invalid table"
                }
                ```
                """))));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        List<StageEvent> events = new ArrayList<>();
        assertThatThrownBy(() -> service.ask(new AskRequest("Show secrets"), events::add))
                .isInstanceOf(GuardRejectedException.class).hasMessageContaining("TABLE_NOT_ALLOWED");

        assertThat(events).anyMatch(e -> e.stage() == Stage.VALIDATE && e.type() == StageEventType.FAILED);

        // Verify concurrency semaphore was released and does not block subsequent requests
        assertThatThrownBy(() -> service.ask(new AskRequest("Show secrets again")))
                .isInstanceOf(GuardRejectedException.class);
    }

    @Test
    void stage5_jdbcRepairBridge_recoversFromDatabaseError() {
        properties.getQuery().setMaxRepairAttempts(2);
        AtomicInteger callCount = new AtomicInteger();

        ChatModel fakeModel = prompt -> {
            int count = callCount.incrementAndGet();
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();

            if (userMsg.contains("Database Error")) {
                // LLM repairs the query based on JDBC error
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```json
                        {
                          "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                          "explanation": "Corrected column reference"
                        }
                        ```
                        """))));
            }

            // Initial query references non-existent column in orders, which passes SqlGuard AST but fails in H2
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id, non_existent_column FROM orders WHERE status = 'PAID'",
                      "explanation": "Query with bad column"
                    }
                    ```
                    """))));
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        List<StageEvent> events = new ArrayList<>();
        QueryResult result = service.ask(new AskRequest("Show paid orders"), events::add);

        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.sql()).contains("SELECT order_id, total_amount FROM orders");
        assertThat(events)
                .anyMatch(e -> e.stage() == Stage.EXECUTE && e.message().contains("Triggering repair bridge"));
    }

    @Test
    void stage5_jdbcRepairBridge_cachesTheRepairedSql() {
        properties.getQuery().setMaxRepairAttempts(2);
        properties.getAnswer().setEnabled(false);
        properties.getCache().setEnabled(true);
        AtomicInteger callCount = new AtomicInteger();
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));

        ChatModel fakeModel = prompt -> {
            callCount.incrementAndGet();
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Database Error")) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```json
                        {
                          "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                          "explanation": "Corrected column reference"
                        }
                        ```
                        """))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id, non_existent_column FROM orders WHERE status = 'PAID'",
                      "explanation": "Query with bad column"
                    }
                    ```
                    """))));
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, cache, null, null);

        QueryResult first = service.ask(new AskRequest("Show paid orders"));
        assertThat(first.sql()).contains("SELECT order_id, total_amount FROM orders");
        assertThat(cache.size()).isEqualTo(1);

        int callsAfterRepair = callCount.get();
        QueryResult second = service.ask(new AskRequest("Show paid orders"));
        assertThat(second.cached()).isTrue();
        assertThat(second.sql()).isEqualTo(first.sql());
        assertThat(callCount.get()).isEqualTo(callsAfterRepair);
    }

    @Test
    void stage5_jdbcRepairBridge_failsWhenRepairedSqlViolatesGuard() {
        properties.getQuery().setMaxRepairAttempts(2);

        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Database Error")) {
                // Repaired SQL references forbidden table
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```json
                        {
                          "sql": "SELECT * FROM forbidden_table",
                          "explanation": "Bad repair"
                        }
                        ```
                        """))));
            }

            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id, bad_column FROM orders",
                      "explanation": "Bad column"
                    }
                    ```
                    """))));
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        List<StageEvent> events = new ArrayList<>();
        assertThatThrownBy(() -> service.ask(new AskRequest("Show orders"), events::add))
                .isInstanceOf(GuardRejectedException.class)
                .hasMessageContaining("Repaired SQL failed security validation");

        assertThat(events).anyMatch(e -> e.stage() == Stage.EXECUTE && e.type() == StageEventType.FAILED);
    }

    @Test
    void stage5_jdbcRepairBridge_failsWhenMaxRepairAttemptsExceeded() {
        properties.getQuery().setMaxRepairAttempts(1);

        // Always returns SQL with bad column that fails in H2
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id, invalid_column FROM orders",
                  "explanation": "Persistently bad column"
                }
                ```
                """))));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        List<StageEvent> events = new ArrayList<>();
        assertThatThrownBy(() -> service.ask(new AskRequest("Show orders"), events::add))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("Database query execution failed");

        assertThat(events).anyMatch(e -> e.stage() == Stage.EXECUTE && e.type() == StageEventType.FAILED);
    }

    @Test
    void stage6_answer_skippedWhenDisabledOrEmptyResult() {
        properties.getAnswer().setEnabled(false);

        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id FROM orders WHERE status = 'PAID'",
                  "explanation": "Paid orders"
                }
                ```
                """))));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        List<StageEvent> events = new ArrayList<>();
        QueryResult result = service.ask(new AskRequest("Show paid orders"), events::add);

        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.answer()).isNull();
        assertThat(events).anyMatch(e -> e.stage() == Stage.ANSWER && e.message().contains("skipped"));
    }

    @Test
    void stage6_answer_skippedWhenZeroRowsReturned() {
        properties.getAnswer().setEnabled(true);

        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id FROM orders WHERE status = 'CANCELLED'",
                  "explanation": "Cancelled orders (none)"
                }
                ```
                """))));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        List<StageEvent> events = new ArrayList<>();
        QueryResult result = service.ask(new AskRequest("Show cancelled orders"), events::add);

        assertThat(result.rowCount()).isEqualTo(0);
        assertThat(result.answer()).isNull();
        assertThat(events).anyMatch(e -> e.stage() == Stage.ANSWER && e.message().contains("skipped"));
    }

    @Test
    void stage6_answer_synthesizesEnglishAnswerWithDataIntegrityRule() {
        AtomicReference<String> capturedUserPrompt = new AtomicReference<>();

        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Summarize")) {
                capturedUserPrompt.set(userMsg);
                return new ChatResponse(List.of(new Generation(new AssistantMessage("Found 2 paid orders."))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                      "explanation": "Paid orders"
                    }
                    ```
                    """))));
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("List paid orders"));

        assertThat(result.answer()).isEqualTo("Found 2 paid orders.");
        assertThat(capturedUserPrompt.get())
                .contains("Summarize the following data into a clear, concise natural language response in English")
                .contains("CRITICAL RULES FOR DATA VALUES").contains("verbatim");
    }

    @Test
    void meterRegistry_recordsFailureMetricsOnError() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT * FROM forbidden_table",
                  "explanation": "Bad query"
                }
                ```
                """))));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, registry);

        assertThatThrownBy(() -> service.ask(new AskRequest("Show forbidden")))
                .isInstanceOf(GuardRejectedException.class);

        var counter = registry.find("nabeh.asks").tag("outcome", "error").tag("error", "GuardRejectedException")
                .counter();

        assertThat(counter).isNotNull();
        assertThat(counter.count()).isEqualTo(1.0);
    }

    @Test
    void nullArgumentValidations() {
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        assertThatThrownBy(() -> service.ask((AskRequest) null)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("request");

        assertThatThrownBy(() -> service.ask(new AskRequest("test"), (Consumer<StageEvent>) null))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("eventConsumer");

        assertThatThrownBy(() -> new DefaultNabehService((ChatModel) null, semanticModel, promptRenderer, sqlGuard,
                executor, properties)).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new DefaultNabehService((ChatClient) null, semanticModel, promptRenderer, sqlGuard,
                executor, properties)).isInstanceOf(NullPointerException.class).hasMessageContaining("chatClient");
    }

    @Test
    void queryCachingReturnsCachedResultWithoutCallingLlm() {
        AtomicInteger llmCalls = new AtomicInteger();
        ChatModel fakeModel = prompt -> {
            llmCalls.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                      "explanation": "Paid orders"
                    }
                    ```
                    """))));
        };

        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));

        properties.getAnswer().setEnabled(false);

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, cache, null, null);

        QueryResult first = service.ask(new AskRequest("Show paid orders"));
        assertThat(first.cached()).isFalse();
        assertThat(llmCalls.get()).isEqualTo(1);

        // Conversational wrapper & punctuation variance still hits the canonical cache
        QueryResult second = service.ask(new AskRequest("Can you please show me paid orders?"));
        assertThat(second.cached()).isTrue();
        assertThat(llmCalls.get()).isEqualTo(1); // No second LLM call!
    }

    @Test
    void semanticCacheHitsAcrossParaphrasedQuestions() {
        AtomicInteger llmCalls = new AtomicInteger(0);
        ChatModel fakeModel = prompt -> {
            llmCalls.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                      "explanation": "Paid orders list"
                    }
                    ```
                    """))));
        };

        // Stub embedder: "top buyers" and "highest spending customers" share high cosine similarity
        QuestionEmbedder embedder = text -> switch (text) {
            case "top buyers" -> new float[] { 1.0f, 0.0f };
            case "highest spending customers" -> new float[] { 0.99f, 0.05f };
            default -> new float[] { 0.0f, 1.0f };
        };

        SemanticNabehQueryCache cache = new SemanticNabehQueryCache(100, Duration.ofMinutes(10), embedder, 0.90);

        properties.getAnswer().setEnabled(false);

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, cache, null, null);

        QueryResult first = service.ask(new AskRequest("top buyers"));
        assertThat(first.cached()).isFalse();
        assertThat(llmCalls.get()).isEqualTo(1);

        // Paraphrased query hits Tier 2 semantic cache
        QueryResult second = service.ask(new AskRequest("highest spending customers"));
        assertThat(second.cached()).isTrue();
        assertThat(llmCalls.get()).isEqualTo(1);
    }

    @Test
    void conversationalMemoryInjectsHistoryIntoGenerationPrompt() {
        AtomicReference<String> capturedPrompt = new AtomicReference<>();
        ChatModel fakeModel = prompt -> {
            String text = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (text.contains("<user_question>") || text.contains("<conversation_history>")) {
                capturedPrompt.set(text);
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(
                    """
                            ```json
                            {
                              "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID' AND shipping_city = 'Cairo'",
                              "explanation": "Cairo paid orders"
                            }
                            ```
                            """))));
        };

        InMemoryNabehConversationMemory memory = new InMemoryNabehConversationMemory(5, Duration.ofMinutes(30));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, null, memory, null);

        service.ask(new AskRequest("Show paid orders", null, "conv-123"));

        // Follow up question
        service.ask(new AskRequest("And only for Cairo?", null, "conv-123"));

        assertThat(capturedPrompt.get()).contains("<conversation_history>").contains("Show paid orders");
    }

    @Test
    void reportModeDropsInsightLimitFromConversationHistory() {
        AtomicReference<String> capturedSystemPrompt = new AtomicReference<>();
        AtomicReference<String> capturedUserPrompt = new AtomicReference<>();
        ChatModel fakeModel = prompt -> {
            for (var instruction : prompt.getInstructions()) {
                if (instruction instanceof SystemMessage systemMessage) {
                    capturedSystemPrompt.set(systemMessage.getText());
                } else if (instruction instanceof UserMessage userMessage
                        && userMessage.getText().contains("<user_question>")) {
                    capturedUserPrompt.set(userMessage.getText());
                }
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                      "explanation": "Paid orders"
                    }
                    ```
                    """))));
        };

        InMemoryNabehConversationMemory memory = new InMemoryNabehConversationMemory(5, Duration.ofMinutes(30));
        memory.addTurn(CallerKeys.conversation(CallerScope.HOST, "conv-report"),
                new ConversationTurn("Show paid orders",
                        "SELECT order_id, total_amount FROM orders WHERE status = 'PAID' LIMIT 10", "Paid orders",
                        "3 rows"));

        DefaultSqlPlanner planner = new DefaultSqlPlanner(ChatClient.builder(fakeModel).build(), semanticModel,
                promptRenderer, sqlGuard, executor, properties, new SqlCandidateExtractor(), null, null, memory, null,
                null, null, null);

        SqlPlanner.PlannedSql planned = planner.plan(new AskRequest("Show paid orders", null, "conv-report"),
                CallerScope.HOST, QueryMode.REPORT, null, event -> {
                }, QueryCancellation.noop());

        assertThat(capturedUserPrompt.get()).contains("<conversation_history>")
                .contains("SELECT order_id, total_amount FROM orders WHERE status = 'PAID'").doesNotContain("LIMIT 10")
                .contains("full-data report export");
        assertThat(capturedSystemPrompt.get()).contains("REPORT EXPORT MODE")
                .contains("Ignore the default result limit");
        assertThat(planned.sql()).doesNotContainIgnoringCase("limit");
    }

    @Test
    void reportModeKeepsExplicitLimitFromConversationHistory() {
        AtomicReference<String> capturedUserPrompt = new AtomicReference<>();
        ChatModel fakeModel = prompt -> {
            for (var instruction : prompt.getInstructions()) {
                if (instruction instanceof UserMessage userMessage
                        && userMessage.getText().contains("<user_question>")) {
                    capturedUserPrompt.set(userMessage.getText());
                }
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(
                    """
                            ```json
                            {
                              "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID' ORDER BY total_amount DESC LIMIT 10",
                              "explanation": "Top paid orders"
                            }
                            ```
                            """))));
        };

        InMemoryNabehConversationMemory memory = new InMemoryNabehConversationMemory(5, Duration.ofMinutes(30));
        memory.addTurn(CallerKeys.conversation(CallerScope.HOST, "conv-top10"), new ConversationTurn(
                "Show top 10 paid orders",
                "SELECT order_id, total_amount FROM orders WHERE status = 'PAID' ORDER BY total_amount DESC LIMIT 10",
                "Top paid orders", "10 rows"));

        DefaultSqlPlanner planner = new DefaultSqlPlanner(ChatClient.builder(fakeModel).build(), semanticModel,
                promptRenderer, sqlGuard, executor, properties, new SqlCandidateExtractor(), null, null, memory, null,
                null, null, null);

        planner.plan(new AskRequest("Show top 10 paid orders", null, "conv-top10"), CallerScope.HOST, QueryMode.REPORT,
                null, event -> {
                }, QueryCancellation.noop());

        assertThat(capturedUserPrompt.get()).contains("<conversation_history>")
                .contains("ORDER BY total_amount DESC LIMIT 10");
    }

    @Test
    void explainGuardDetectsFullTableScanAndAttachesWarning() {
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                  "explanation": "Paid orders"
                }
                ```
                """))));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, null, null, new DefaultExplainPlanAnalyzer());

        QueryResult result = service.ask(new AskRequest("Show paid orders"));
        assertThat(result.warnings()).anyMatch(w -> w.contains("table scan"));
    }

    @Test
    void questionExceedingMaxLength_throwsQuestionRejectedException() {
        properties.getQuery().setMaxQuestionChars(20);
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        assertThatThrownBy(() -> service.ask(new AskRequest("This question is way too long for twenty characters")))
                .isInstanceOf(QuestionRejectedException.class).hasMessageContaining("exceeds maximum allowed");
    }

    @Test
    void explainFailClosed_throwsGuardRejectedExceptionWithExplainUnavailable() {
        properties.getQuery().setExplainCheckEnabled(true);
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id FROM orders",
                  "explanation": "test"
                }
                ```
                """))));

        ExplainPlanAnalyzer failingAnalyzer = (conn, sql, dialect, maxRows) -> ExplainPlanAnalyzer.ExplainAnalysis
                .failed(List.of("Dialect not supported"));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, null, null, failingAnalyzer);

        assertThatThrownBy(() -> service.ask(new AskRequest("Show orders"))).isInstanceOf(GuardRejectedException.class)
                .satisfies(e -> {
                    GuardRejectedException gre = (GuardRejectedException) e;
                    assertThat(gre.getViolations()).anyMatch(v -> "EXPLAIN_UNAVAILABLE".equals(v.code()));
                });
    }

    @Test
    void explainUnknownColumn_triggersRepairAndExecutes() {
        properties.getQuery().setExplainCheckEnabled(true);
        AtomicInteger chatCalls = new AtomicInteger();
        ChatModel fakeModel = prompt -> {
            boolean repair = chatCalls.getAndIncrement() > 0;
            String sql = repair ? "SELECT order_id FROM orders" : "SELECT created_at FROM orders";
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "%s",
                      "explanation": "test"
                    }
                    ```
                    """.formatted(sql)))));
        };

        ExplainPlanAnalyzer analyzer = (conn, sql, dialect, maxRows) -> {
            if (sql.contains("created_at")) {
                return ExplainPlanAnalyzer.ExplainAnalysis.failed(
                        List.of("EXPLAIN execution failed or unsupported: Unknown column 'created_at' in 'field list'"),
                        "42S22");
            }
            return ExplainPlanAnalyzer.ExplainAnalysis.ok(1, "ok", List.of());
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, null, null, analyzer);

        QueryResult result = service.ask(new AskRequest("Show orders"));
        assertThat(result.sql()).containsIgnoringCase("order_id");
        assertThat(chatCalls.get()).isGreaterThan(1);
    }

    @Test
    void llmTimeout_throwsLlmUnavailableException() {
        properties.getAi().setRequestTimeout(Duration.ofMillis(50));
        ChatModel slowModel = prompt -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        };

        DefaultNabehService service = new DefaultNabehService(slowModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        assertThatThrownBy(() -> service.ask(new AskRequest("Show slow query")))
                .isInstanceOf(LlmUnavailableException.class).hasMessageContaining("timed out");
    }

    @Test
    void conversationMemory_isolatedByCallerScope() {
        AtomicReference<String> lastPrompt = new AtomicReference<>();
        ChatModel fakeModel = prompt -> {
            String text = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            lastPrompt.set(text);
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id FROM orders",
                      "explanation": "orders"
                    }
                    ```
                    """))));
        };

        InMemoryNabehConversationMemory memory = new InMemoryNabehConversationMemory(5, Duration.ofMinutes(30));
        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, null, memory, null);

        CallerScope userA = new CallerScope("userA", "tenant1");
        CallerScope userB = new CallerScope("userB", "tenant1");

        // User A asks a question in conversation session-1
        service.ask(new AskRequest("User A question", null, "session-1"), userA, event -> {
        }, QueryCancellation.noop());

        // User B asks in the same session-1
        service.ask(new AskRequest("User B question", null, "session-1"), userB, event -> {
        }, QueryCancellation.noop());

        // User B's prompt should NOT contain User A's question because conversation memory is partitioned by
        // CallerScope!
        assertThat(lastPrompt.get()).doesNotContain("User A question");
    }

    @Test
    void schemaLinking_omittedFromPrompt_stillAllowedByGuard() throws Exception {
        String yamlWithCustomers = """
                nabeh-semantic-layer-version: 1
                catalog: test_retail
                dialect: h2
                tables:
                  - name: orders
                    description: "Orders"
                    columns:
                      - name: order_id
                        type: integer
                        pk: true
                  - name: customers
                    description: "Customer accounts"
                    columns:
                      - name: id
                        type: integer
                        pk: true
                      - name: name
                        type: varchar
                """;
        SemanticModel twoTableModel = new SemanticModelLoader().load(yamlWithCustomers);
        SqlGuard twoTableGuard = new SqlGuard(twoTableModel);

        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE IF NOT EXISTS customers (id INT PRIMARY KEY, name VARCHAR(50))");
            stmt.execute("INSERT INTO customers VALUES (1, 'Alice')");
        }

        // Selection includes ONLY orders table, customers is omitted (only in catalogIndex)
        SchemaPromptSelection selection = new SchemaPromptSelection(SelectionMode.LINKED,
                Map.of("orders", List.of("order_id")), Set.of(), List.of(), List.of(), List.of("customers"), 0,
                Set.of(), Set.of("orders"), Map.of("orders", 1.0), false);
        SchemaLinkResult linkResult = new SchemaLinkResult(selection, "- Relevant table: `orders`",
                "linked tables=[orders]", "ok");
        SchemaLinker mockLinker = req -> linkResult;

        AtomicReference<String> capturedSysPrompt = new AtomicReference<>();
        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("<user_question>")) {
                capturedSysPrompt.set(prompt.getInstructions().get(0).getText());
            }
            // Generates SQL using customers table which was omitted from prompt selection
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT id, name FROM customers",
                      "explanation": "Customers query"
                    }
                    ```
                    """))));
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, twoTableModel, promptRenderer, twoTableGuard,
                executor, properties, new SqlCandidateExtractor(), null, null, null, null, null, null, mockLinker);

        QueryResult result = service.ask(new AskRequest("Show customers"));

        assertThat(result.rowCount()).isGreaterThanOrEqualTo(1);
        assertThat(result.sql()).startsWith("SELECT id, name FROM customers");
        // Ensure customers table details were NOT in the rendered system prompt table section
        assertThat(capturedSysPrompt.get()).contains("### Table: `orders`");
        assertThat(capturedSysPrompt.get()).doesNotContain("### Table: `customers`");
        // But customers appears in catalog index
        assertThat(capturedSysPrompt.get()).contains("- `customers`");
    }

    @Test
    void schemaLinking_timeoutResult_doesNotPutInCache() {
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));
        properties.getCache().setEnabled(true);

        SchemaPromptSelection selection = SchemaPromptSelection.full(semanticModel);
        SchemaLinkResult timeoutResult = new SchemaLinkResult(selection, "", "fallback", "timeout");
        SchemaLinker timeoutLinker = req -> timeoutResult;

        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id FROM orders",
                  "explanation": "Orders query"
                }
                ```
                """))));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, cache, null, null, null, null, timeoutLinker);

        QueryResult result = service.ask(new AskRequest("Show orders"));
        assertThat(result.rowCount()).isGreaterThanOrEqualTo(0);

        // Cache must NOT contain this query because linking timed out (FR20, D16)
        assertThat(cache.size()).isEqualTo(0);
    }

    @Test
    void schemaLinking_compactMode_doesNotPutInCache() {
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));
        properties.getCache().setEnabled(true);

        SchemaPromptSelection selection = new SchemaPromptSelection(SelectionMode.COMPACT,
                Map.of("orders", List.of("order_id")), Set.of(), List.of(), List.of(), List.of(), 0, Set.of(), Set.of(),
                Map.of(), false);
        SchemaLinkResult compactResult = new SchemaLinkResult(selection, "", "mode=COMPACT degraded=true", "fallback");
        SchemaLinker compactLinker = req -> compactResult;

        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id FROM orders",
                  "explanation": "Orders query"
                }
                ```
                """))));

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, cache, null, null, null, null, compactLinker);

        QueryResult result = service.ask(new AskRequest("Show orders"));
        assertThat(result.rowCount()).isGreaterThanOrEqualTo(0);

        // A small catalog is not on the degraded tier, so a forced COMPACT answer is not stored.
        assertThat(cache.size()).isEqualTo(0);
    }

    @Test
    void wideCatalogCompactAnswer_isReusedOnTheNextAsk() {
        properties.getSchemaLinking().setFullRenderMaxTables(0);
        properties.getAnswer().setEnabled(false);
        properties.getCache().setEnabled(true);
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));
        AtomicInteger calls = new AtomicInteger();

        DefaultNabehService service = new DefaultNabehService(countingModel(calls), semanticModel, promptRenderer,
                sqlGuard, executor, properties, new SqlCandidateExtractor(), null, cache, null, null);

        QueryResult first = service.ask(new AskRequest("Which hubs handled delivered shipments?"));
        assertThat(first.cached()).isFalse();
        assertThat(calls.get()).isGreaterThan(0);
        assertThat(cache.size()).isEqualTo(1);

        int callsAfterFirst = calls.get();
        QueryResult second = service.ask(new AskRequest("Which hubs handled delivered shipments?"));
        assertThat(second.cached()).isTrue();
        assertThat(second.sql()).isEqualTo(first.sql());
        assertThat(calls.get()).isEqualTo(callsAfterFirst);
    }

    @Test
    void cacheHitReexecutesSqlWithoutCallingTheModelAgain() {
        properties.getAnswer().setEnabled(false);
        AtomicInteger llmCalls = new AtomicInteger();
        AtomicInteger executions = new AtomicInteger();
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));
        DefaultNabehService service = new DefaultNabehService(countingModel(llmCalls), semanticModel, promptRenderer,
                sqlGuard, countingExecutor(executions), properties, new SqlCandidateExtractor(), null, cache, null,
                null);

        QueryResult first = service.ask(new AskRequest("Show paid orders"));
        QueryResult second = service.ask(new AskRequest("Show paid orders"));

        assertThat(first.cached()).isFalse();
        assertThat(second.cached()).isTrue();
        assertThat(second.sql()).isEqualTo(first.sql());
        assertThat(second.rowCount()).isEqualTo(first.rowCount());
        assertThat(llmCalls).hasValue(1);
        assertThat(executions).hasValue(2);
    }

    @Test
    void useCacheFalseRegeneratesSqlAndReplacesTheCachedStatement() {
        properties.getAnswer().setEnabled(false);
        AtomicInteger llmCalls = new AtomicInteger();
        ChatModel model = prompt -> {
            int call = llmCalls.incrementAndGet();
            String sql = call == 1 ? "SELECT order_id FROM orders WHERE status = 'PAID'"
                    : "SELECT order_id, status FROM orders WHERE status = 'PAID'";
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {"sql": "%s", "explanation": "test"}
                    ```
                    """.formatted(sql)))));
        };
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));
        DefaultNabehService service = new DefaultNabehService(model, semanticModel, promptRenderer, sqlGuard, executor,
                properties, new SqlCandidateExtractor(), null, cache, null, null);

        QueryResult first = service.ask(new AskRequest("Show paid orders"));
        QueryResult refreshed = service.ask(new AskRequest("Show paid orders", null, null, false));
        QueryResult cached = service.ask(new AskRequest("Show paid orders"));

        assertThat(first.sql()).doesNotContain(", status");
        assertThat(refreshed.cached()).isFalse();
        assertThat(refreshed.sql()).contains(", status");
        assertThat(cached.cached()).isTrue();
        assertThat(cached.sql()).isEqualTo(refreshed.sql());
        assertThat(llmCalls).hasValue(2);
    }

    @Test
    void negativeFeedbackEvictsSqlAndTheNextAskMisses() {
        properties.getAnswer().setEnabled(false);
        AtomicInteger llmCalls = new AtomicInteger();
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(100, Duration.ofMinutes(10));
        DefaultNabehService service = new DefaultNabehService(countingModel(llmCalls), semanticModel, promptRenderer,
                sqlGuard, executor, properties, new SqlCandidateExtractor(), null, cache, null, null);

        String question = "Show paid orders";
        QueryResult first = service.ask(new AskRequest(question));
        QueryResult second = service.ask(new AskRequest(question));
        assertThat(second.cached()).isTrue();

        service.evictCachedSql(CallerScope.HOST, question, first.sql());

        QueryResult third = service.ask(new AskRequest(question));
        assertThat(third.cached()).isFalse();
        assertThat(llmCalls).hasValue(2);
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void schemaLinking_repairExpansion_widensSelectionOnMissingColumn() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        // Initial selection only has order_id
        SchemaPromptSelection initialSelection = new SchemaPromptSelection(SelectionMode.LINKED,
                Map.of("orders", List.of("order_id")), Set.of(), List.of(), List.of(), List.of(), 0, Set.of(),
                Set.of("orders"), Map.of("orders", 1.0), false);
        SchemaLinkResult initialResult = new SchemaLinkResult(initialSelection, "", "linked tables=[orders]", "ok");
        SchemaLinker linker = req -> initialResult;

        AtomicInteger callCount = new AtomicInteger();

        ChatModel fakeModel = prompt -> {
            int count = callCount.incrementAndGet();
            if (count == 1) {
                // First attempt generates SQL with column-not-found JDBC 42122 error referencing shipping_city
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```json
                        {
                          "sql": "SELECT o.shipping_city FROM orders x",
                          "explanation": "Attempt 1 with alias mismatch"
                        }
                        ```
                        """))));
            } else {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```json
                        {
                          "sql": "SELECT order_id, shipping_city FROM orders",
                          "explanation": "Attempt 2 corrected"
                        }
                        ```
                        """))));
            }
        };

        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), registry, null, null, null, null, null, linker);

        QueryResult result = service.ask(new AskRequest("Show shipping cities"));
        assertThat(result.rowCount()).isGreaterThanOrEqualTo(0);
        assertThat(result.sql()).startsWith("SELECT order_id, shipping_city FROM orders");

        // Repair expansion metric recorded
        assertThat(registry.find("nabeh.schema.linking.repairs.expanded").counter().count()).isEqualTo(1.0);
        // Linking recall and miss metrics recorded
        assertThat(registry.find("nabeh.schema.linking.tables").summary()).isNotNull();
        assertThat(registry.find("nabeh.schema.linking.recall.tables").summary()).isNotNull();
    }

    @Test
    void mutativeQuestion_rejectedBeforeModelCall() {
        AtomicInteger calls = new AtomicInteger();
        DefaultNabehService service = new DefaultNabehService(countingModel(calls), semanticModel, promptRenderer,
                sqlGuard, executor, properties);

        assertThatThrownBy(() -> service.ask(new AskRequest("delete Ahmed Hassan from customers")))
                .isInstanceOf(QuestionRejectedException.class)
                .hasFieldOrPropertyWithValue("errorCode", QuestionRejectedException.MUTATIVE_INTENT)
                .hasMessage(QuestionRejectedException.MUTATIVE_INTENT_MESSAGE);
        assertThat(calls).hasValue(0);
    }

    @Test
    void guardDisabled_sendsMutativeQuestionToTheModel() {
        properties.getGuard().setDmlIntentCheckEnabled(false);
        AtomicInteger calls = new AtomicInteger();
        DefaultNabehService service = new DefaultNabehService(countingModel(calls), semanticModel, promptRenderer,
                sqlGuard, executor, properties);

        QueryResult result = service.ask(new AskRequest("delete Ahmed Hassan from customers"));
        assertThat(calls.get()).isGreaterThan(0);
        assertThat(result.sql()).containsIgnoringCase("SELECT");
    }

    @Test
    void cacheHit_isServedEvenWhenWordingIsMutative() {
        properties.getAnswer().setEnabled(false);
        CachedSql cached = new CachedSql("SELECT order_id FROM orders", null, "en");
        NabehQueryCache cache = new NabehQueryCache() {
            @Override
            public Optional<CachedSql> get(String cacheKey) {
                return Optional.of(cached);
            }

            @Override
            public void put(String cacheKey, CachedSql result) {
            }

            @Override
            public void invalidate(String cacheKey) {
            }

            @Override
            public void invalidateMatching(String partition, String sql) {
            }

            @Override
            public void invalidateAll() {
            }

            @Override
            public long size() {
                return 1;
            }
        };
        AtomicInteger calls = new AtomicInteger();
        DefaultNabehService service = new DefaultNabehService(countingModel(calls), semanticModel, promptRenderer,
                sqlGuard, executor, properties, new SqlCandidateExtractor(), null, cache, null, null);

        QueryResult result = service.ask(new AskRequest("delete Ahmed Hassan from customers"));
        assertThat(result.cached()).isTrue();
        assertThat(result.sql()).containsIgnoringCase("orders");
        assertThat(result.rowCount()).isGreaterThan(0);
        assertThat(calls).hasValue(0);
    }

    @Test
    void cacheHit_isServedWhenConcurrencyLimitIsExhausted() {
        properties.getAnswer().setEnabled(false);
        properties.getQuery().setMaxConcurrentQueries(0);
        CachedSql cached = new CachedSql("SELECT order_id FROM orders", null, "en");
        NabehQueryCache cache = new NabehQueryCache() {
            @Override
            public Optional<CachedSql> get(String cacheKey) {
                return Optional.of(cached);
            }

            @Override
            public void put(String cacheKey, CachedSql result) {
            }

            @Override
            public void invalidate(String cacheKey) {
            }

            @Override
            public void invalidateMatching(String partition, String sql) {
            }

            @Override
            public void invalidateAll() {
            }

            @Override
            public long size() {
                return 1;
            }
        };
        AtomicInteger calls = new AtomicInteger();
        DefaultNabehService service = new DefaultNabehService(countingModel(calls), semanticModel, promptRenderer,
                sqlGuard, executor, properties, new SqlCandidateExtractor(), null, cache, null, null);

        QueryResult result = service.ask(new AskRequest("show all orders"));

        assertThat(result.cached()).isTrue();
        assertThat(result.rowCount()).isGreaterThan(0);
        assertThat(calls).hasValue(0);
    }

    @Test
    void customPackOverlay_addsDmlWordsAdditively() throws Exception {
        Path overlay = Files.createTempDirectory("dml-pack-overlay");
        Path enPack = overlay.resolve("packs/en");
        Files.createDirectories(enPack);
        Files.writeString(enPack.resolve("dml-intent-lexicon.yaml"), """
                lookahead-tokens: 4
                mutative-verbs: [zap]
                preambles: [please]
                """);
        LocaleRegistry reg = LocaleRegistry.load(List.of(LocaleRegistry.DEFAULT_LOCATION, overlay.toUri().toString()),
                "en", List.of("en", "ar"));
        LanguagePacks packs = LanguagePacks.load(reg);
        AtomicInteger calls = new AtomicInteger();
        DefaultNabehService service = DefaultNabehService
                .builder(countingModel(calls), semanticModel, promptRenderer, sqlGuard, executor, properties)
                .languagePacks(packs).build();

        assertThatThrownBy(() -> service.ask(new AskRequest("zap the archive")))
                .isInstanceOf(QuestionRejectedException.class)
                .hasFieldOrPropertyWithValue("errorCode", QuestionRejectedException.MUTATIVE_INTENT);
        assertThat(calls).hasValue(0);

        assertThatThrownBy(() -> service.ask(new AskRequest("delete all customers")))
                .isInstanceOf(QuestionRejectedException.class)
                .hasFieldOrPropertyWithValue("errorCode", QuestionRejectedException.MUTATIVE_INTENT);
        assertThat(calls).hasValue(0);
    }

    private ReadOnlyQueryExecutor countingExecutor(AtomicInteger executions) {
        return new ReadOnlyQueryExecutor(dataSource) {
            @Override
            public ExecutionResult execute(String sql, int timeoutSeconds, int maxRows, long maxBytes,
                    QueryCancellation cancellation) throws SQLException {
                executions.incrementAndGet();
                return super.execute(sql, timeoutSeconds, maxRows, maxBytes, cancellation);
            }
        };
    }

    private static ChatModel countingModel(AtomicInteger calls) {
        return prompt -> {
            calls.incrementAndGet();
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Summarize")) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("Counted."))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                      "explanation": "Paid orders"
                    }
                    ```
                    """))));
        };
    }

    @Test
    void ask_withScalarCountQuery_usesFastScalarPathWithoutLlmCall() {
        AtomicInteger summarizeCalls = new AtomicInteger();
        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Summarize")) {
                summarizeCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("LLM summary"))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT COUNT(*) FROM orders",
                      "explanation": "Count of orders"
                    }
                    ```
                    """))));
        };
        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("How many orders?"));

        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.answer()).isEqualTo("Total count is 3.");
        assertThat(summarizeCalls).hasValue(0);
    }

    @Test
    void ask_withScalarSumQuery_appendsUnitAndSkipsLlmCall() {
        AtomicInteger summarizeCalls = new AtomicInteger();
        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Summarize")) {
                summarizeCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("LLM summary"))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT SUM(total_amount) FROM orders WHERE status = 'PAID'",
                      "explanation": "Total revenue"
                    }
                    ```
                    """))));
        };
        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("What is total paid revenue?"));

        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.answer()).isEqualTo("Total sum is 400.00 EGP.");
        assertThat(summarizeCalls).hasValue(0);
    }

    @Test
    void ask_withScalarArabicQuery_returnsArabicFastScalarAnswer() {
        AtomicInteger summarizeCalls = new AtomicInteger();
        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Summarize")) {
                summarizeCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("LLM summary"))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT COUNT(*) FROM orders",
                      "explanation": "Count of orders"
                    }
                    ```
                    """))));
        };
        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("كم عدد الطلبات؟"));

        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.answer()).isEqualTo("العدد الإجمالي هو 3.");
        assertThat(summarizeCalls).hasValue(0);
    }

    @Test
    void ask_withScalarFastPathDisabled_callsLlm() {
        properties.getAnswer().setFastScalar(false);
        AtomicInteger summarizeCalls = new AtomicInteger();
        ChatModel fakeModel = prompt -> {
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Summarize")) {
                summarizeCalls.incrementAndGet();
                return new ChatResponse(List.of(new Generation(new AssistantMessage("LLM generated summary."))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT COUNT(*) FROM orders",
                      "explanation": "Count of orders"
                    }
                    ```
                    """))));
        };
        DefaultNabehService service = new DefaultNabehService(fakeModel, semanticModel, promptRenderer, sqlGuard,
                executor, properties);

        QueryResult result = service.ask(new AskRequest("How many orders?"));

        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.answer()).isEqualTo("LLM generated summary.");
        assertThat(summarizeCalls).hasValue(1);
    }
}
