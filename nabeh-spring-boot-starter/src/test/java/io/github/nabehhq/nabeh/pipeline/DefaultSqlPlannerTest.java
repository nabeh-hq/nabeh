package io.github.nabehhq.nabeh.pipeline;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.LlmUnavailableException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QuestionRejectedException;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.cache.CachedSql;
import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.DefaultExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.ExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticModelLoader;
import io.github.nabehhq.nabeh.core.semantic.linking.KeywordSchemaLinker;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaLinker;
import io.github.nabehhq.nabeh.properties.NabehProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class DefaultSqlPlannerTest {

    private static final String YAML = """
            nabeh-semantic-layer-version: 1
            catalog: test_retail
            dialect: h2
            tables:
              - name: orders
                description: "Orders"
                synonyms: ["purchases", "sales"]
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

    private SemanticModel semanticModel;
    private SchemaPromptRenderer promptRenderer;
    private SqlGuard sqlGuard;
    private ReadOnlyQueryExecutor executor;
    private NabehProperties properties;
    private JdbcDataSource dataSource;

    @BeforeEach
    void setUp() throws Exception {
        semanticModel = new SemanticModelLoader().load(YAML);
        promptRenderer = new SchemaPromptRenderer();
        sqlGuard = new SqlGuard(semanticModel);

        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:planner_test;DB_CLOSE_DELAY=-1");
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

    /* ------------------------------------------------------------------ */
    // validate() method tests
    /* ------------------------------------------------------------------ */

    @Test
    void validate_returnsSanitizedSql() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))));

        SqlPlanner.PlannedSql result = planner.validate("SELECT order_id FROM orders", QueryMode.INSIGHT,
                QueryCancellation.noop());

        assertThat(result.sql()).containsIgnoringCase("SELECT order_id FROM orders");
        assertThat(result.sql()).containsIgnoringCase("LIMIT 10"); // default limit injected
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void validate_reportMode_usesReportMaxRows() {
        properties.getReport().setMaxRows(500);
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))));

        SqlPlanner.PlannedSql unbounded = planner.validate("SELECT order_id FROM orders", QueryMode.REPORT,
                QueryCancellation.noop());
        assertThat(unbounded.sql()).containsIgnoringCase("SELECT order_id FROM orders");
        // Report mode should not inject default limit
        assertThat(unbounded.sql()).doesNotContainIgnoringCase("LIMIT");

        SqlPlanner.PlannedSql underReportCap = planner.validate("SELECT order_id FROM orders LIMIT 300",
                QueryMode.REPORT, QueryCancellation.noop());
        assertThat(underReportCap.sql()).containsIgnoringCase("LIMIT 300");

        SqlPlanner.PlannedSql overReportCap = planner.validate("SELECT order_id FROM orders LIMIT 9999",
                QueryMode.REPORT, QueryCancellation.noop());
        assertThat(overReportCap.sql()).containsIgnoringCase("LIMIT 500");
        assertThat(overReportCap.sql()).doesNotContain("9999");
    }

    @Test
    void validate_rejectsInvalidSql() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))));

        assertThatThrownBy(
                () -> planner.validate("SELECT * FROM forbidden_table", QueryMode.INSIGHT, QueryCancellation.noop()))
                        .isInstanceOf(GuardRejectedException.class);
    }

    @Test
    void validate_throwsOnNullSql() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))));

        assertThatThrownBy(() -> planner.validate(null, QueryMode.INSIGHT, QueryCancellation.noop()))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void validate_throwsOnNullMode() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))));

        assertThatThrownBy(() -> planner.validate("SELECT 1", null, QueryCancellation.noop()))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void validate_throwsOnNullCancellation() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))));

        assertThatThrownBy(() -> planner.validate("SELECT 1", QueryMode.INSIGHT, null))
                .isInstanceOf(NullPointerException.class);
    }

    /* ------------------------------------------------------------------ */
    // validateAndExplain() method tests
    /* ------------------------------------------------------------------ */

    @Test
    void validateAndExplain_passesWithValidSql() {
        properties.getQuery().setExplainCheckEnabled(true);
        DefaultSqlPlanner planner = createPlannerWithExplain(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))));

        SqlPlanner.PlannedSql result = planner.validateAndExplain("SELECT order_id FROM orders", QueryMode.INSIGHT,
                QueryCancellation.noop());

        assertThat(result.sql()).containsIgnoringCase("SELECT order_id FROM orders");
        assertThat(result.stageTimings()).containsKey(Stage.EXPLAIN);
    }

    @Test
    void validateAndExplain_rejectsRunawayScan() {
        properties.getQuery().setExplainCheckEnabled(true);
        ExplainPlanAnalyzer runawayAnalyzer = (conn, sql, dialect, maxRows) -> ExplainPlanAnalyzer.ExplainAnalysis
                .runaway(50000, "TABLE SCAN scanCount: 50000", List.of("Runaway scan detected"));

        DefaultSqlPlanner planner = createPlannerWithExplain(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), runawayAnalyzer);

        assertThatThrownBy(
                () -> planner.validateAndExplain("SELECT * FROM orders", QueryMode.INSIGHT, QueryCancellation.noop()))
                        .isInstanceOf(GuardRejectedException.class).satisfies(e -> {
                            GuardRejectedException gre = (GuardRejectedException) e;
                            assertThat(gre.getViolations()).anyMatch(v -> "EXPLAIN_RUNAWAY_SCAN".equals(v.code()));
                        });
    }

    @Test
    void validateAndExplain_rejectsExplainFailure() {
        properties.getQuery().setExplainCheckEnabled(true);
        ExplainPlanAnalyzer failingAnalyzer = (conn, sql, dialect, maxRows) -> ExplainPlanAnalyzer.ExplainAnalysis
                .failed(List.of("Dialect not supported"), "00000");

        DefaultSqlPlanner planner = createPlannerWithExplain(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))), failingAnalyzer);

        assertThatThrownBy(() -> planner.validateAndExplain("SELECT order_id FROM orders", QueryMode.INSIGHT,
                QueryCancellation.noop())).isInstanceOf(GuardRejectedException.class).satisfies(e -> {
                    GuardRejectedException gre = (GuardRejectedException) e;
                    assertThat(gre.getViolations()).anyMatch(v -> "EXPLAIN_UNAVAILABLE".equals(v.code()));
                });
    }

    @Test
    void validateAndExplain_skipsExplainWhenDisabled() {
        properties.getQuery().setExplainCheckEnabled(false);
        DefaultSqlPlanner planner = createPlannerWithExplain(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))));

        SqlPlanner.PlannedSql result = planner.validateAndExplain("SELECT order_id FROM orders", QueryMode.INSIGHT,
                QueryCancellation.noop());

        assertThat(result.sql()).containsIgnoringCase("SELECT order_id FROM orders");
        assertThat(result.stageTimings()).doesNotContainKey(Stage.EXPLAIN);
    }

    @Test
    void validateAndExplain_cancellationBeforeExplain() {
        properties.getQuery().setExplainCheckEnabled(true);
        DefaultSqlPlanner planner = createPlannerWithExplain(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("unused")))));

        QueryCancellation cancelled = new QueryCancellation() {
            @Override
            public boolean isCancelled() {
                return true;
            }

            @Override
            public void cancel() {
            }
        };

        assertThatThrownBy(
                () -> planner.validateAndExplain("SELECT order_id FROM orders", QueryMode.INSIGHT, cancelled))
                        .isInstanceOf(NabehException.class).hasFieldOrPropertyWithValue("errorCode", "QUERY_CANCELLED");
    }

    /* ------------------------------------------------------------------ */
    // plan() - null argument validation
    /* ------------------------------------------------------------------ */

    @Test
    void plan_throwsOnNullRequest() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1")))));

        assertThatThrownBy(() -> planner.plan(null, CallerScope.HOST, QueryMode.INSIGHT, null, event -> {
        }, QueryCancellation.noop())).isInstanceOf(NullPointerException.class);
    }

    @Test
    void plan_throwsOnNullScope() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1")))));

        assertThatThrownBy(() -> planner.plan(new AskRequest("test"), null, QueryMode.INSIGHT, null, event -> {
        }, QueryCancellation.noop())).isInstanceOf(NullPointerException.class);
    }

    @Test
    void plan_throwsOnNullEvents() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1")))));

        assertThatThrownBy(() -> planner.plan(new AskRequest("test"), CallerScope.HOST, QueryMode.INSIGHT, null, null,
                QueryCancellation.noop())).isInstanceOf(NullPointerException.class);
    }

    @Test
    void plan_throwsOnNullCancellation() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1")))));

        assertThatThrownBy(
                () -> planner.plan(new AskRequest("test"), CallerScope.HOST, QueryMode.INSIGHT, null, event -> {
                }, null)).isInstanceOf(NullPointerException.class);
    }

    /* ------------------------------------------------------------------ */
    // plan() - question length validation
    /* ------------------------------------------------------------------ */

    @Test
    void plan_rejectsQuestionExceedingMaxLength() {
        properties.getQuery().setMaxQuestionChars(20);
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1")))));

        assertThatThrownBy(() -> planner.plan(new AskRequest("This question is way too long for twenty characters"),
                CallerScope.HOST, QueryMode.INSIGHT, null, event -> {
                }, QueryCancellation.noop())).isInstanceOf(QuestionRejectedException.class)
                        .hasMessageContaining("exceeds maximum allowed");
    }

    /* ------------------------------------------------------------------ */
    // plan() - DML intent guard
    /* ------------------------------------------------------------------ */

    @Test
    void plan_rejectsMutativeQuestion() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1")))));

        assertThatThrownBy(() -> planner.plan(new AskRequest("delete all orders from the database"), CallerScope.HOST,
                QueryMode.INSIGHT, null, event -> {
                }, QueryCancellation.noop())).isInstanceOf(QuestionRejectedException.class)
                        .hasFieldOrPropertyWithValue("errorCode", QuestionRejectedException.MUTATIVE_INTENT);
    }

    @Test
    void plan_dmlGuardDisabled_allowsMutativeQuestion() {
        properties.getGuard().setDmlIntentCheckEnabled(false);
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id FROM orders",
                  "explanation": "test"
                }
                ```
                """))));
        DefaultSqlPlanner planner = createPlanner(fakeModel);

        SqlPlanner.PlannedSql result = planner.plan(new AskRequest("delete all orders"), CallerScope.HOST,
                QueryMode.INSIGHT, null, event -> {
                }, QueryCancellation.noop());

        assertThat(result.sql()).containsIgnoringCase("SELECT order_id FROM orders");
    }

    /* ------------------------------------------------------------------ */
    // plan() - cache hit
    /* ------------------------------------------------------------------ */

    @Test
    void plan_servesCachedSqlWithoutCallingLlm() {
        properties.getCache().setEnabled(true);
        AtomicInteger llmCalls = new AtomicInteger(0);
        ChatModel fakeModel = prompt -> {
            llmCalls.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        };

        // Pre-populate the cache with a valid SQL so the planner serves it directly
        CachedSql cached = new CachedSql("SELECT order_id FROM orders", null, "en");
        NabehQueryCache cache = new NabehQueryCache() {
            @Override
            public Optional<CachedSql> get(String cacheKey) {
                return Optional.of(cached);
            }

            @Override
            public Optional<CachedSql> get(String cacheKey, String question, String partition) {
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

        DefaultSqlPlanner planner = createPlanner(fakeModel, null, cache, null);

        SqlPlanner.PlannedSql result = planner.plan(new AskRequest("Show paid orders"), CallerScope.HOST,
                QueryMode.INSIGHT, null, event -> {
                }, QueryCancellation.noop());

        assertThat(result.cached()).isTrue();
        assertThat(result.sql()).containsIgnoringCase("SELECT order_id FROM orders");
        assertThat(llmCalls.get()).isZero(); // No LLM call — served from cache
    }

    @Test
    void plan_cacheSkippedForReportMode() {
        properties.getCache().setEnabled(true);
        AtomicInteger llmCalls = new AtomicInteger(0);
        ChatModel fakeModel = prompt -> {
            llmCalls.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id FROM orders",
                      "explanation": "test"
                    }
                    ```
                    """))));
        };

        NabehQueryCache cache = mock(NabehQueryCache.class);

        DefaultSqlPlanner planner = createPlanner(fakeModel, null, cache, null);

        SqlPlanner.PlannedSql result = planner.plan(new AskRequest("Show orders"), CallerScope.HOST, QueryMode.REPORT,
                null, event -> {
                }, QueryCancellation.noop());

        assertThat(result.cached()).isFalse();
        assertThat(llmCalls.get()).isEqualTo(1);
        verifyNoInteractions(cache);
    }

    @Test
    void plan_cacheHit_validatesCachedSql() {
        properties.getCache().setEnabled(true);
        CachedSql invalidCached = new CachedSql("SELECT * FROM forbidden_table", null, "en");
        NabehQueryCache cache = new NabehQueryCache() {
            @Override
            public Optional<CachedSql> get(String cacheKey) {
                return Optional.of(invalidCached);
            }

            @Override
            public Optional<CachedSql> get(String cacheKey, String question, String partition) {
                return Optional.of(invalidCached);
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

        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1")))), null, cache,
                null);

        assertThatThrownBy(
                () -> planner.plan(new AskRequest("Show orders"), CallerScope.HOST, QueryMode.INSIGHT, null, event -> {
                }, QueryCancellation.noop())).isInstanceOf(GuardRejectedException.class)
                        .hasMessageContaining("Cached SQL failed security validation");
    }

    /* ------------------------------------------------------------------ */
    // plan() - self-repair loop
    /* ------------------------------------------------------------------ */

    @Test
    void plan_selfRepair_correctsInitialViolation() {
        AtomicInteger callCount = new AtomicInteger();
        ChatModel fakeModel = prompt -> {
            int count = callCount.incrementAndGet();
            if (count == 1) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```json
                        {
                          "sql": "SELECT * FROM forbidden_secret_table",
                          "explanation": "Invalid table"
                        }
                        ```
                        """))));
            } else {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```json
                        {
                          "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                          "explanation": "Fixed"
                        }
                        ```
                        """))));
            }
        };

        DefaultSqlPlanner planner = createPlanner(fakeModel);

        List<StageEvent> events = new ArrayList<>();
        SqlPlanner.PlannedSql result = planner.plan(new AskRequest("Show paid orders"), CallerScope.HOST,
                QueryMode.INSIGHT, null, events::add, QueryCancellation.noop());

        assertThat(result.sql()).containsIgnoringCase("SELECT order_id, total_amount FROM orders");
        assertThat(callCount.get()).isGreaterThanOrEqualTo(2);
        assertThat(events).anyMatch(e -> e.message().contains("self-repair"));
    }

    @Test
    void plan_selfRepair_failsWhenMaxRepairAttemptsExceeded() {
        properties.getQuery().setMaxRepairAttempts(2);
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT * FROM forbidden_secret_table",
                  "explanation": "Invalid table"
                }
                ```
                """))));

        DefaultSqlPlanner planner = createPlanner(fakeModel);

        List<StageEvent> events = new ArrayList<>();
        assertThatThrownBy(() -> planner.plan(new AskRequest("Show secrets"), CallerScope.HOST, QueryMode.INSIGHT, null,
                events::add, QueryCancellation.noop())).isInstanceOf(GuardRejectedException.class)
                        .hasMessageContaining("TABLE_NOT_ALLOWED");

        assertThat(events).anyMatch(e -> e.stage() == Stage.VALIDATE && e.type().name().equals("FAILED"));
    }

    /* ------------------------------------------------------------------ */
    // plan() - EXPLAIN guard
    /* ------------------------------------------------------------------ */

    @Test
    void plan_explainGuard_detectsFullTableScan() {
        properties.getQuery().setExplainCheckEnabled(true);
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                  "explanation": "Paid orders"
                }
                ```
                """))));

        DefaultSqlPlanner planner = createPlannerWithExplain(fakeModel);

        SqlPlanner.PlannedSql result = planner.plan(new AskRequest("Show paid orders"), CallerScope.HOST,
                QueryMode.INSIGHT, null, event -> {
                }, QueryCancellation.noop());

        assertThat(result.sql()).containsIgnoringCase("SELECT order_id, total_amount FROM orders");
        assertThat(result.warnings()).anyMatch(w -> w.contains("table scan"));
    }

    @Test
    void plan_explainGuard_rejectsRunawayQuery() {
        properties.getQuery().setExplainCheckEnabled(true);
        ExplainPlanAnalyzer runawayAnalyzer = (conn, sql, dialect, maxRows) -> ExplainPlanAnalyzer.ExplainAnalysis
                .runaway(50000, "TABLE SCAN scanCount: 50000", List.of("Runaway scan detected"));

        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT * FROM orders",
                  "explanation": "test"
                }
                ```
                """))));

        DefaultSqlPlanner planner = createPlannerWithExplain(fakeModel, runawayAnalyzer);

        assertThatThrownBy(() -> planner.plan(new AskRequest("Show all orders"), CallerScope.HOST, QueryMode.INSIGHT,
                null, event -> {
                }, QueryCancellation.noop())).isInstanceOf(GuardRejectedException.class).satisfies(e -> {
                    GuardRejectedException gre = (GuardRejectedException) e;
                    assertThat(gre.getViolations()).anyMatch(v -> "EXPLAIN_RUNAWAY_SCAN".equals(v.code()));
                });
    }

    @Test
    void plan_explainGuard_repair_recoversFromSyntaxError() {
        properties.getQuery().setExplainCheckEnabled(true);
        properties.getQuery().setMaxRepairAttempts(2);
        AtomicInteger callCount = new AtomicInteger();

        ChatModel fakeModel = prompt -> {
            int count = callCount.incrementAndGet();
            if (count == 1) {
                // Initial query references non-existent column
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```json
                        {
                          "sql": "SELECT created_at FROM orders",
                          "explanation": "test"
                        }
                        ```
                        """))));
            } else {
                // Repaired query
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```json
                        {
                          "sql": "SELECT order_id FROM orders",
                          "explanation": "Fixed"
                        }
                        ```
                        """))));
            }
        };

        ExplainPlanAnalyzer analyzer = (conn, sql, dialect, maxRows) -> {
            if (sql.contains("created_at")) {
                return ExplainPlanAnalyzer.ExplainAnalysis.failed(
                        List.of("EXPLAIN execution failed or unsupported: Unknown column 'created_at'"), "42S22");
            }
            return ExplainPlanAnalyzer.ExplainAnalysis.ok(1, "ok", List.of());
        };

        DefaultSqlPlanner planner = createPlannerWithExplain(fakeModel, analyzer);

        SqlPlanner.PlannedSql result = planner.plan(new AskRequest("Show orders"), CallerScope.HOST, QueryMode.INSIGHT,
                null, event -> {
                }, QueryCancellation.noop());

        assertThat(result.sql()).containsIgnoringCase("SELECT order_id FROM orders");
        assertThat(callCount.get()).isGreaterThan(1);
    }

    /* ------------------------------------------------------------------ */
    // plan() - cancellation
    /* ------------------------------------------------------------------ */

    @Test
    void plan_cancellationBeforeInterpret() {
        DefaultSqlPlanner planner = createPlanner(
                prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1")))));

        QueryCancellation cancelled = new QueryCancellation() {
            @Override
            public boolean isCancelled() {
                return true;
            }

            @Override
            public void cancel() {
            }
        };

        assertThatThrownBy(
                () -> planner.plan(new AskRequest("Show orders"), CallerScope.HOST, QueryMode.INSIGHT, null, event -> {
                }, cancelled)).isInstanceOf(NabehException.class).hasFieldOrPropertyWithValue("errorCode",
                        "QUERY_CANCELLED");
    }

    /* ------------------------------------------------------------------ */
    // plan() - LLM timeout
    /* ------------------------------------------------------------------ */

    @Test
    void plan_llmTimeout_throwsLlmUnavailableException() {
        properties.getAi().setRequestTimeout(Duration.ofMillis(100));
        CountDownLatch block = new CountDownLatch(1);
        ChatModel slowModel = prompt -> {
            try {
                block.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("SELECT 1"))));
        };

        DefaultSqlPlanner planner = createPlanner(slowModel);

        try {
            assertThatThrownBy(() -> planner.plan(new AskRequest("Show slow query"), CallerScope.HOST,
                    QueryMode.INSIGHT, null, event -> {
                    }, QueryCancellation.noop())).isInstanceOf(LlmUnavailableException.class)
                            .hasMessageContaining("timed out");
        } finally {
            block.countDown();
        }
    }

    /* ------------------------------------------------------------------ */
    // plan() - beforeExpensiveStages hook
    /* ------------------------------------------------------------------ */

    @Test
    void plan_beforeExpensiveStages_hook_isCalled() {
        AtomicBoolean hookCalled = new AtomicBoolean(false);
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id FROM orders",
                  "explanation": "test"
                }
                ```
                """))));

        DefaultSqlPlanner planner = createPlanner(fakeModel);

        planner.plan(new AskRequest("Show orders"), CallerScope.HOST, QueryMode.INSIGHT, null, event -> {
        }, QueryCancellation.noop(), () -> hookCalled.set(true));

        assertThat(hookCalled.get()).isTrue();
    }

    /* ------------------------------------------------------------------ */
    // plan() - report mode
    /* ------------------------------------------------------------------ */

    @Test
    void plan_reportMode_doesNotInjectDefaultLimit() {
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id FROM orders",
                  "explanation": "test"
                }
                ```
                """))));

        DefaultSqlPlanner planner = createPlanner(fakeModel);

        SqlPlanner.PlannedSql result = planner.plan(new AskRequest("Show orders"), CallerScope.HOST, QueryMode.REPORT,
                null, event -> {
                }, QueryCancellation.noop());

        assertThat(result.sql()).containsIgnoringCase("SELECT order_id FROM orders");
        // Report mode should not inject the default LIMIT 10
        assertThat(result.sql()).doesNotContainIgnoringCase("LIMIT 10");
    }

    /* ------------------------------------------------------------------ */
    // plan() - fast mode skips interpretation
    /* ------------------------------------------------------------------ */

    @Test
    void plan_fastMode_skipsInterpretation() {
        properties.getPipeline().setFastMode(true);
        AtomicInteger callCount = new AtomicInteger(0);
        ChatModel fakeModel = prompt -> {
            callCount.incrementAndGet();
            // In fast mode, the model should only be called once for generation
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id FROM orders",
                      "explanation": "test"
                    }
                    ```
                    """))));
        };

        DefaultSqlPlanner planner = createPlanner(fakeModel);

        List<StageEvent> events = new ArrayList<>();
        planner.plan(new AskRequest("Show orders"), CallerScope.HOST, QueryMode.INSIGHT, null, events::add,
                QueryCancellation.noop());

        assertThat(events).anyMatch(e -> e.message().contains("Fast Mode"));
        assertThat(callCount.get()).isEqualTo(1);
    }

    /* ------------------------------------------------------------------ */
    // plan() - feedback (repair attempt)
    /* ------------------------------------------------------------------ */

    @Test
    void plan_withFeedback_usesDatabaseErrorForRepair() {
        properties.getQuery().setMaxRepairAttempts(2);
        AtomicInteger callCount = new AtomicInteger();

        ChatModel fakeModel = prompt -> {
            callCount.incrementAndGet();
            String userMsg = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
            if (userMsg.contains("Database Error")) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        ```json
                        {
                          "sql": "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'",
                          "explanation": "Corrected"
                        }
                        ```
                        """))));
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "SELECT order_id, non_existent_column FROM orders WHERE status = 'PAID'",
                      "explanation": "Bad column"
                    }
                    ```
                    """))));
        };

        DefaultSqlPlanner planner = createPlanner(fakeModel);

        SqlPlanner.PlanFeedback feedback = new SqlPlanner.PlanFeedback(
                "SELECT order_id, non_existent_column FROM orders", "Column 'NON_EXISTENT_COLUMN' not found");

        SqlPlanner.PlannedSql result = planner.plan(new AskRequest("Show paid orders"), CallerScope.HOST,
                QueryMode.INSIGHT, feedback, event -> {
                }, QueryCancellation.noop());

        assertThat(result.sql()).containsIgnoringCase("SELECT order_id, total_amount FROM orders");
        assertThat(callCount.get()).isEqualTo(1);
    }

    /* ------------------------------------------------------------------ */
    // plan() - stage timings
    /* ------------------------------------------------------------------ */

    @Test
    void plan_returnsStageTimings() {
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id FROM orders",
                  "explanation": "test"
                }
                ```
                """))));

        DefaultSqlPlanner planner = createPlanner(fakeModel);

        SqlPlanner.PlannedSql result = planner.plan(new AskRequest("Show orders"), CallerScope.HOST, QueryMode.INSIGHT,
                null, event -> {
                }, QueryCancellation.noop());

        assertThat(result.stageTimings()).containsKey(Stage.INTERPRET);
        assertThat(result.stageTimings()).containsKey(Stage.PLAN);
        assertThat(result.stageTimings()).containsKey(Stage.GENERATE);
        assertThat(result.stageTimings()).containsKey(Stage.VALIDATE);
    }

    /* ------------------------------------------------------------------ */
    // plan() - detected language
    /* ------------------------------------------------------------------ */

    @Test
    void plan_detectsArabicLanguage() {
        ChatModel fakeModel = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {
                  "sql": "SELECT order_id FROM orders",
                  "explanation": "test"
                }
                ```
                """))));

        DefaultSqlPlanner planner = createPlanner(fakeModel);

        SqlPlanner.PlannedSql result = planner.plan(new AskRequest("أظهر الطلبات"), CallerScope.HOST, QueryMode.INSIGHT,
                null, event -> {
                }, QueryCancellation.noop());

        assertThat(result.detectedLanguage()).isEqualTo("ar");
    }

    /* ------------------------------------------------------------------ */
    // Constructor null checks
    /* ------------------------------------------------------------------ */

    @Test
    void constructor_throwsOnNullChatModel() {
        assertThatThrownBy(() -> new DefaultSqlPlanner((ChatModel) null, semanticModel, promptRenderer, sqlGuard,
                executor, properties)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("chatModel");
    }

    @Test
    void constructor_throwsOnNullSemanticModel() {
        assertThatThrownBy(() -> new DefaultSqlPlanner(mock(ChatModel.class), null, promptRenderer, sqlGuard, executor,
                properties)).isInstanceOf(NullPointerException.class).hasMessageContaining("semanticModel");
    }

    @Test
    void constructor_throwsOnNullSqlGuard() {
        assertThatThrownBy(() -> new DefaultSqlPlanner(mock(ChatModel.class), semanticModel, promptRenderer, null,
                executor, properties)).isInstanceOf(NullPointerException.class).hasMessageContaining("sqlGuard");
    }

    /* ------------------------------------------------------------------ */
    // Helpers
    /* ------------------------------------------------------------------ */

    private DefaultSqlPlanner createPlanner(ChatModel chatModel) {
        return createPlanner(chatModel, null, null, null);
    }

    private DefaultSqlPlanner createPlanner(ChatModel chatModel, SchemaLinker linker, NabehQueryCache cache,
            ExplainPlanAnalyzer explainAnalyzer) {
        SchemaLinker effectiveLinker = linker != null ? linker
                : new KeywordSchemaLinker(properties.getSchemaLinking().toPlannerOptions());
        return new DefaultSqlPlanner(ChatClient.builder(chatModel).build(), semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), null, cache, null, explainAnalyzer, null, null,
                effectiveLinker);
    }

    private DefaultSqlPlanner createPlannerWithExplain(ChatModel chatModel) {
        return createPlannerWithExplain(chatModel, new DefaultExplainPlanAnalyzer());
    }

    private DefaultSqlPlanner createPlannerWithExplain(ChatModel chatModel, ExplainPlanAnalyzer analyzer) {
        return createPlanner(chatModel, null, null, analyzer);
    }
}
