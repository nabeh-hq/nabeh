package io.github.nabehhq.nabeh.audit;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import io.github.nabehhq.nabeh.api.AskOrigin;
import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerKeys;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.core.QueryMode;
import io.github.nabehhq.nabeh.core.executor.ReadOnlyQueryExecutor;
import io.github.nabehhq.nabeh.core.guard.SqlGuard;
import io.github.nabehhq.nabeh.core.memory.InMemoryNabehConversationMemory;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticModelLoader;
import io.github.nabehhq.nabeh.pipeline.DefaultNabehService;
import io.github.nabehhq.nabeh.pipeline.SqlCandidateExtractor;
import io.github.nabehhq.nabeh.pipeline.SqlPlanner;
import io.github.nabehhq.nabeh.properties.NabehProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AskAuditPipelineTest {

    private static final String SQL = "SELECT order_id, total_amount FROM orders WHERE status = 'PAID'";

    private SemanticModel semanticModel;
    private ReadOnlyQueryExecutor executor;
    private NabehProperties properties;
    private InMemoryAskAudit audit;
    private InMemoryNabehConversationMemory memory;
    private ScriptedPlanner planner;

    @BeforeEach
    void setUp() throws Exception {
        semanticModel = new SemanticModelLoader().load("""
                nabeh-semantic-layer-version: 1
                catalog: test_retail
                dialect: h2
                tables:
                  - name: orders
                    description: Orders
                    columns:
                      - name: order_id
                        type: integer
                      - name: status
                        type: varchar
                      - name: total_amount
                        type: decimal
                settings:
                  defaultLimit: 10
                  maxLimit: 100
                """);
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:audit-pipeline;DB_CLOSE_DELAY=-1");
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS orders");
            statement.execute(
                    "CREATE TABLE orders (order_id INT PRIMARY KEY, status VARCHAR(20), total_amount DECIMAL(10,2))");
            statement.execute("INSERT INTO orders VALUES (1, 'PAID', 150.00)");
        }
        executor = new ReadOnlyQueryExecutor(dataSource);
        properties = new NabehProperties();
        properties.getQuery().setMaxRepairAttempts(0);
        audit = new InMemoryAskAudit();
        memory = new InMemoryNabehConversationMemory(5, Duration.ofHours(2));
        planner = new ScriptedPlanner();
    }

    @Test
    void twoAsksInOneSessionStayOrderedAndClearingMemoryKeepsThem() throws Exception {
        DefaultNabehService service = service();
        CallerScope scope = new CallerScope("admin");
        service.ask(new AskRequest("first question", "Africa/Cairo", "conv-1", false, Boolean.FALSE, null), scope,
                event -> {
                }, QueryCancellation.noop(), AskOrigin.REST);
        Thread.sleep(5);
        service.ask(new AskRequest("second question", "Africa/Cairo", "conv-1"), scope, event -> {
        }, QueryCancellation.noop(), AskOrigin.MCP);

        assertThat(audit.list()).extracting(AskAuditRecord::question).containsExactly("first question",
                "second question");
        AskAuditRecord first = audit.list().get(0);
        assertThat(first.sessionId()).isEqualTo("conv-1");
        assertThat(first.sqlText()).isEqualTo(SQL);
        assertThat(first.explanation()).isEqualTo("paid totals");
        assertThat(first.answer()).isNull();
        assertThat(first.outcome()).isEqualTo(AskAuditOutcome.SUCCESS);
        assertThat(first.useCache()).isFalse();
        assertThat(first.answerRequested()).isEqualTo(AnswerRequested.FALSE);
        assertThat(first.origin()).isEqualTo(AskOrigin.REST);
        assertThat(first.stageTimingsJson()).contains("PLAN");
        assertThat(first.toString()).doesNotContain("150");
        assertThat(audit.list().get(1).origin()).isEqualTo(AskOrigin.MCP);
        assertThat(audit.list().get(1).answerRequested()).isEqualTo(AnswerRequested.DEFAULT);
        assertThat(audit.list().get(1).answer()).isEqualTo("paid in Cairo");

        memory.clear(CallerKeys.conversation(scope, "conv-1"));
        assertThat(memory.getHistory(CallerKeys.conversation(scope, "conv-1"))).isEmpty();
        assertThat(audit.list()).hasSize(2);
    }

    @Test
    void theSameSessionIdFromTwoCallersStaysSeparate() {
        DefaultNabehService service = service();
        service.ask(new AskRequest("from a", null, "conv-1"), new CallerScope("a", "tenant-a"), event -> {
        }, QueryCancellation.noop(), AskOrigin.REST);
        service.ask(new AskRequest("from b", null, "conv-1"), new CallerScope("a", "tenant-b"), event -> {
        }, QueryCancellation.noop(), AskOrigin.REST);

        assertThat(audit.list()).extracting(AskAuditRecord::tenantId).containsExactlyInAnyOrder("tenant-a", "tenant-b");
    }

    @Test
    void aFailureBeforeSqlAndAFailureAfterSqlAreBothRows() {
        DefaultNabehService service = service();
        planner.failure = new NabehException("QUESTION_REJECTED", "too vague");
        assertThatThrownBy(() -> service.ask(new AskRequest("vague", null, "conv-err")))
                .isInstanceOf(NabehException.class);
        AskAuditRecord early = audit.list().get(0);
        assertThat(early.outcome()).isEqualTo(AskAuditOutcome.ERROR);
        assertThat(early.sqlText()).isNull();
        assertThat(early.errorType()).isEqualTo("NabehException");
        assertThat(early.question()).isEqualTo("vague");

        planner.failure = new GuardRejectedException("blocked", "SELECT secret FROM orders", List.of());
        assertThatThrownBy(() -> service.ask(new AskRequest("blocked", null, "conv-err")))
                .isInstanceOf(GuardRejectedException.class);
        AskAuditRecord guarded = audit.list().get(1);
        assertThat(guarded.outcome()).isEqualTo(AskAuditOutcome.ERROR);
        assertThat(guarded.sqlText()).isEqualTo("SELECT secret FROM orders");
        assertThat(guarded.errorType()).isEqualTo("GuardRejectedException");
        assertThat(guarded.explanation()).isNull();
    }

    @Test
    void cancellationWritesOneRowAndKeepsThePlannedSql() {
        planner.sql = SQL;
        DefaultNabehService service = service();
        QueryCancellation cancellation = new QueryCancellation() {
            @Override
            public boolean isCancelled() {
                return true;
            }

            @Override
            public void cancel() {
            }
        };
        assertThatThrownBy(() -> service.ask(new AskRequest("stop", null, "conv-cancel"), CallerScope.HOST, event -> {
        }, cancellation, AskOrigin.REST)).isInstanceOf(NabehException.class).hasMessageContaining("cancelled");

        assertThat(audit.list()).hasSize(1);
        AskAuditRecord row = audit.list().get(0);
        assertThat(row.cancelled()).isTrue();
        assertThat(row.outcome()).isEqualTo(AskAuditOutcome.ERROR);
        assertThat(row.errorType()).isEqualTo("NabehException");
        assertThat(row.sqlText()).isEqualTo(SQL);
    }

    @Test
    void aMissingOrOversizedSessionIdIsNullAndTheQuestionIsKept() {
        DefaultNabehService service = service();
        service.ask(new AskRequest("no session"));
        service.ask(new AskRequest("long session", null, "x".repeat(129)));

        assertThat(audit.list()).extracting(AskAuditRecord::sessionId).containsExactly(null, null);
        assertThat(audit.list()).extracting(AskAuditRecord::question).containsExactly("no session", "long session");
        assertThat(audit.list()).extracting(AskAuditRecord::origin).containsOnly(AskOrigin.INTERNAL);
    }

    @Test
    void aFailedAuditWriteDoesNotFailTheAsk() {
        AtomicInteger writes = new AtomicInteger();
        AskAudit exploding = new AskAudit() {
            @Override
            public void record(AskAuditRecord record) {
                writes.incrementAndGet();
                throw new IllegalStateException("database down");
            }

            @Override
            public int deleteExpired(Instant cutoff) {
                return 0;
            }

            @Override
            public List<AskAuditRecord> list() {
                return List.of();
            }
        };
        QueryResult result = service(exploding).ask(new AskRequest("still answered"));

        assertThat(result.sql()).isEqualTo(SQL);
        assertThat(writes).hasValue(1);
    }

    @Test
    void disabledAuditWritesNothing() {
        properties.getAudit().setEnabled(false);
        QueryResult result = service().ask(new AskRequest("quiet"));

        assertThat(result.answer()).isEqualTo("paid in Cairo");
        assertThat(audit.list()).isEmpty();
    }

    private DefaultNabehService service() {
        return service(audit);
    }

    private DefaultNabehService service(AskAudit store) {
        ChatModel model = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("paid in Cairo"))));
        return new DefaultNabehService(ChatClient.builder(model).build(), semanticModel, new SchemaPromptRenderer(),
                new SqlGuard(semanticModel), executor, properties, new SqlCandidateExtractor(), null, null, memory,
                null, null, null, null, planner, store);
    }

    private static final class ScriptedPlanner implements SqlPlanner {
        private String sql = SQL;
        private RuntimeException failure;

        @Override
        public PlannedSql plan(AskRequest request, CallerScope scope, QueryMode mode, PlanFeedback feedback,
                Consumer<StageEvent> events, QueryCancellation cancellation) {
            if (failure != null) {
                RuntimeException thrown = failure;
                failure = null;
                throw thrown;
            }
            return new PlannedSql(sql, request.question(), "en", List.of("watch the scan"), 1L, Map.of(Stage.PLAN, 4L),
                    "paid totals", false, false, null, null);
        }

        @Override
        public PlannedSql validate(String sql, QueryMode mode, QueryCancellation cancellation) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PlannedSql validateAndExplain(String sql, QueryMode mode, QueryCancellation cancellation) {
            throw new UnsupportedOperationException();
        }
    }
}
