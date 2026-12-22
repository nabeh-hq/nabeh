package io.github.nabehhq.nabeh.observe;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.cache.InMemoryNabehQueryCache;
import io.github.nabehhq.nabeh.core.executor.ExecutionResult;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.DefaultExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.ExplainPlanAnalyzer;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticModelLoader;
import io.github.nabehhq.nabeh.pipeline.DefaultNabehService;
import io.github.nabehhq.nabeh.pipeline.DefaultSqlPlanner;
import io.github.nabehhq.nabeh.pipeline.SqlCandidateExtractor;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;

import static org.assertj.core.api.Assertions.assertThat;

class NabehStageObservationTest {

    private static final String SQL = "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'";
    private static final String YAML = """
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
                  - name: status
                    type: varchar
                  - name: total_amount
                    type: decimal
            settings:
              defaultLimit: 10
              maxLimit: 100
            """;

    private SemanticModel semanticModel;
    private SchemaPromptRenderer promptRenderer;
    private SqlGuard sqlGuard;
    private ReadOnlyQueryExecutor executor;
    private NabehProperties properties;
    private SimpleMeterRegistry meters;
    private ObservationRegistry observations;
    private final List<String> trace = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        semanticModel = new SemanticModelLoader().load(YAML);
        promptRenderer = new SchemaPromptRenderer();
        sqlGuard = new SqlGuard(semanticModel);
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:otel_pipeline;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute("DROP ALL OBJECTS");
            stmt.execute(
                    "CREATE TABLE orders (order_id INT PRIMARY KEY, status VARCHAR(20), total_amount DECIMAL(10,2))");
            stmt.execute("INSERT INTO orders VALUES (1, 'PAID', 150.00)");
        }
        executor = new ReadOnlyQueryExecutor(dataSource);
        properties = new NabehProperties();
        properties.getAnswer().setEnabled(false);
        properties.getQuery().setExplainCheckEnabled(true);
        meters = new SimpleMeterRegistry();
        meters.config().meterFilter(new NabehObservationMeterFilter());
        observations = ObservationRegistry.create();
        observations.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStart(Observation.Context context) {
                Observation parent = observations.getCurrentObservation();
                String parentName = parent == null ? "" : parent.getContext().getName();
                trace.add("start " + context.getName() + " parent=" + parentName + " stage=" + value(context, "stage")
                        + " attempt=" + value(context, "attempt"));
            }

            @Override
            public void onStop(Observation.Context context) {
                trace.add("stop " + context.getName() + " stage=" + value(context, "stage") + " attempt="
                        + value(context, "attempt"));
            }
        });
    }

    @Test
    void askOpensEachStageAndRecordsExplainOnce() {
        QueryResult result = ask(chat(SQL), executor, null);
        assertThat(result.stageTimings()).containsKey(Stage.EXPLAIN);
        assertThat(stages("stop")).containsExactly("INTERPRET", "PLAN", "GENERATE", "VALIDATE", "EXPLAIN", "EXECUTE",
                "ANSWER");
        assertThat(meters.get("nabeh.stage.explain").timer().count()).isEqualTo(1);
        assertThat(meters.get("nabeh.stage.generate").timer().count()).isEqualTo(1);
        assertThat(trace).noneMatch(line -> line.contains("nabeh.question") || line.contains("nabeh.sql"));
        assertThat(meterTags()).noneMatch(tag -> tag.equals("actor") || tag.equals("tenant")
                || tag.equals("nabeh.actor") || tag.equals("nabeh.tenant"));
    }

    @Test
    void explainOffRecordsNoExplainTiming() {
        properties.getQuery().setExplainCheckEnabled(false);
        QueryResult result = ask(chat(SQL), executor, null);
        assertThat(result.stageTimings()).doesNotContainKey(Stage.EXPLAIN);
        assertThat(meters.find("nabeh.stage.explain").timer()).isNull();
        assertThat(stages("stop")).doesNotContain("EXPLAIN");
    }

    @Test
    void cacheHitSkipsPlanningSpans() {
        properties.getCache().setEnabled(true);
        InMemoryNabehQueryCache cache = new InMemoryNabehQueryCache(10, Duration.ofMinutes(5));
        ask(chat(SQL), executor, cache);
        trace.clear();
        QueryResult second = ask(chat(SQL), executor, cache);
        assertThat(second.cached()).isTrue();
        assertThat(stages("stop")).containsExactly("VALIDATE", "EXECUTE", "ANSWER");
        assertThat(second.stageTimings()).doesNotContainKey(Stage.EXPLAIN);
        assertThat(meters.find("nabeh.stage.explain").timers()).hasSize(1);
    }

    @Test
    void explainRepairIsASiblingSpanAndDoesNotReopenValidate() {
        AtomicInteger analyzes = new AtomicInteger();
        AtomicReference<String> analyzerParent = new AtomicReference<>();
        ExplainPlanAnalyzer analyzer = (connection, sql, dialect, maxEstimatedRows) -> {
            if (analyzes.incrementAndGet() == 1) {
                return new ExplainPlanAnalyzer.ExplainAnalysis(ExplainPlanAnalyzer.Status.FAILED, 0, null,
                        List.of("unknown column sentinel"), "42S22");
            }
            Observation current = observations.getCurrentObservation();
            analyzerParent.set(current.getContext().getName() + ":"
                    + current.getContext().getLowCardinalityKeyValue("stage").getValue());
            return ExplainPlanAnalyzer.ExplainAnalysis.ok(1, null, List.of());
        };
        ChatModel model = prompt -> sqlResponse(SQL);
        properties.getQuery().setMaxRepairAttempts(2);
        DefaultNabehService service = new DefaultNabehService(model, semanticModel, promptRenderer, sqlGuard, executor,
                properties, new SqlCandidateExtractor(), meters, null, null, analyzer, null, null, null, null, null,
                null, observations);
        QueryResult planned = service.ask(new AskRequest("paid orders", null, null, false), CallerScope.HOST, event -> {
        }, QueryCancellation.noop());
        assertThat(planned.stageTimings()).containsKey(Stage.EXPLAIN);
        assertThat(trace).anyMatch(line -> line.startsWith("stop nabeh.stage stage=EXPLAIN attempt=1"));
        assertThat(trace)
                .anyMatch(line -> line.contains("parent=nabeh.ask") && line.contains("stage=EXPLAIN attempt=2"));
        assertThat(stages("stop").stream().filter("VALIDATE"::equals).count()).isEqualTo(1);
        assertThat(stages("stop").stream().filter("EXPLAIN"::equals).count()).isEqualTo(2);
        assertThat(analyzerParent.get()).isEqualTo("nabeh.stage:EXPLAIN");
    }

    @Test
    void validateAndExplainOpensOneAttemptOnlyWhenTheCheckRuns() {
        DefaultSqlPlanner planner = planner(chat(SQL), (connection, sql, dialect, maxEstimatedRows) -> {
            Observation current = observations.getCurrentObservation();
            assertThat(current.getContext().getName()).isEqualTo("nabeh.stage");
            assertThat(value(current.getContext(), "attempt")).isEqualTo("1");
            return ExplainPlanAnalyzer.ExplainAnalysis.ok(1, null, List.of());
        });
        var planned = planner.validateAndExplain(SQL, QueryMode.REPORT, QueryCancellation.noop());
        assertThat(planned.stageTimings()).containsKey(Stage.EXPLAIN);
        assertThat(stages("stop")).containsExactly("EXPLAIN");

        trace.clear();
        properties.getQuery().setExplainCheckEnabled(false);
        var skipped = planner(chat(SQL), (connection, sql, dialect, max) -> {
            throw new AssertionError("explain must not run");
        }).validateAndExplain(SQL, QueryMode.REPORT, QueryCancellation.noop());
        assertThat(skipped.stageTimings()).doesNotContainKey(Stage.EXPLAIN);
        assertThat(trace).isEmpty();
    }

    @Test
    void statementsAreKeptPerAttemptAndTruncated() {
        properties.getOtel().setIncludeStatement(true);
        properties.getOtel().setStatementMaxLength(64);
        String question = "q".repeat(80);
        observations.observationConfig().observationFilter(new NabehObservationFilter(true));
        List<String> sqlKeys = new ArrayList<>();
        observations.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                var sql = context.getHighCardinalityKeyValue("nabeh.sql");
                var asked = context.getHighCardinalityKeyValue("nabeh.question");
                if (sql != null) {
                    sqlKeys.add(context.getName() + ":" + value(context, "stage") + ":" + sql.getValue());
                }
                if ("nabeh.ask".equals(context.getName()) && asked != null) {
                    sqlKeys.add("question:" + asked.getValue());
                }
            }
        });
        ask(chat(SQL), executor, null, new AskRequest(question, null, null, false));
        assertThat(sqlKeys)
                .anyMatch(line -> line.startsWith("question:") && line.endsWith(NabehTextRedaction.TRUNCATION_MARKER));
        assertThat(sqlKeys).anyMatch(line -> line.contains("GENERATE") && line.contains("SELECT"));
        assertThat(sqlKeys).anyMatch(line -> line.contains("VALIDATE"));
        assertThat(sqlKeys).anyMatch(line -> line.contains("EXECUTE"));
    }

    @Test
    void jdbcRepairClosesTheFailedExecuteSpan() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ReadOnlyQueryExecutor flaky = new ReadOnlyQueryExecutor(executor.getDataSource()) {
            @Override
            public ExecutionResult execute(String sql, int timeoutSeconds, int maxRows, long maxBytes,
                    QueryCancellation cancellation) throws SQLException {
                if (calls.incrementAndGet() == 1) {
                    throw new SQLException("unknown column", "42S22");
                }
                return NabehStageObservationTest.this.executor.execute(sql, timeoutSeconds, maxRows, maxBytes,
                        cancellation);
            }
        };
        properties.getQuery().setMaxRepairAttempts(1);
        ask(chat(SQL), flaky, null);
        assertThat(stages("stop").stream().filter("EXECUTE"::equals).count()).isEqualTo(2);
        int firstStop = indexOfPrefix("stop nabeh.stage stage=EXECUTE attempt=1");
        int secondStart = indexOfPrefix("start nabeh.stage parent=nabeh.ask stage=EXECUTE attempt=2");
        assertThat(firstStop).isGreaterThanOrEqualTo(0);
        assertThat(secondStart).isGreaterThan(firstStop);
    }

    private QueryResult ask(ChatModel model, ReadOnlyQueryExecutor queryExecutor, InMemoryNabehQueryCache cache) {
        return ask(model, queryExecutor, cache, new AskRequest("paid orders", null, null, true, false, null));
    }

    private QueryResult ask(ChatModel model, ReadOnlyQueryExecutor queryExecutor, InMemoryNabehQueryCache cache,
            AskRequest request) {
        DefaultNabehService service = new DefaultNabehService(model, semanticModel, promptRenderer, sqlGuard,
                queryExecutor, properties, new SqlCandidateExtractor(), meters, cache, null,
                new DefaultExplainPlanAnalyzer(), null, null, null, null, null, null, observations);
        return service.ask(request, new CallerScope("actor-1", "tenant-1"), event -> {
        }, QueryCancellation.noop());
    }

    private DefaultSqlPlanner planner(ChatModel model, ExplainPlanAnalyzer analyzer) {
        return new DefaultSqlPlanner(ChatClient.builder(model).build(), semanticModel, promptRenderer, sqlGuard,
                executor, properties, new SqlCandidateExtractor(), meters, null, null, analyzer, null, null, null,
                observations);
    }

    private static ChatModel chat(String sql) {
        return prompt -> sqlResponse(sql);
    }

    private static ChatResponse sqlResponse(String sql) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                ```json
                {"sql": "%s", "explanation": "test"}
                ```
                """.formatted(sql)))));
    }

    private List<String> stages(String event) {
        return trace.stream().filter(line -> line.startsWith(event + " nabeh.stage")).map(line -> {
            int stage = line.indexOf("stage=");
            return stage < 0 ? "" : line.substring(stage + "stage=".length()).split(" ")[0];
        }).filter(stage -> !stage.isEmpty()).toList();
    }

    private List<String> meterTags() {
        List<String> tags = new ArrayList<>();
        for (Meter meter : meters.getMeters()) {
            meter.getId().getTags().forEach(tag -> tags.add(tag.getKey()));
        }
        return tags;
    }

    private int indexOfPrefix(String prefix) {
        for (int i = 0; i < trace.size(); i++) {
            if (trace.get(i).startsWith(prefix)) {
                return i;
            }
        }
        return -1;
    }

    private static String value(Observation.Context context, String key) {
        var found = context.getLowCardinalityKeyValue(key);
        return found == null ? "" : found.getValue();
    }
}
