package io.github.nabehhq.nabeh.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.ColumnMeta;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.SqlRunRequest;
import io.github.nabehhq.nabeh.api.SqlRunResult;
import io.github.nabehhq.nabeh.api.SqlRunnerService;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.api.StageEvent;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;
import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.web.SanitizedSchemaFactory;
import io.github.nabehhq.nabeh.web.SanitizedSchemaResponse;
import io.github.nabehhq.nabeh.web.SanitizedTableDto;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NabehMcpToolsTest {

    private FakeService service;
    private McpCallerResolver resolver;
    private NabehMcpProperties properties;
    private SemanticModel model;
    private NabehMcpTools tools;

    @BeforeEach
    void setUp() {
        service = new FakeService();
        resolver = mock(McpCallerResolver.class);
        when(resolver.resolve(any())).thenReturn(new CallerScope("ada"));
        properties = new NabehMcpProperties();
        properties.setMaxPreviewRows(2);
        model = model();
        tools = new NabehMcpTools(service, model, new SanitizedSchemaFactory(), resolver, properties, null, null);
    }

    @Test
    void ask_truncatesPreviewAndPassesScope() {
        service.result = result(3);

        AskToolResult payload = tools.ask("revenue in Cairo", "Africa/Cairo", "conv-1", null, null);

        assertThat(service.calls).isEqualTo(1);
        assertThat(service.lastRequest.question()).isEqualTo("revenue in Cairo");
        assertThat(service.lastRequest.timezone()).isEqualTo("Africa/Cairo");
        assertThat(service.lastRequest.conversationId()).isEqualTo("conv-1");
        assertThat(service.lastScope.actorId()).isEqualTo("ada");
        assertThat(payload.rows()).hasSize(2);
        assertThat(payload.rowCount()).isEqualTo(3);
        assertThat(payload.truncated()).isTrue();
        assertThat(payload.warnings()).contains("Showing 2 of 3 rows.");
        assertThat(payload.sql()).isEqualTo("SELECT 1");
        assertThat(payload.answer()).isEqualTo("two");
    }

    @Test
    void ask_includeSqlFalse_blanksSqlAfterThePipelineRuns() {
        properties.setIncludeSql(false);
        service.result = result(1);

        AskToolResult payload = tools.ask("revenue", null, null, null, null);

        assertThat(service.calls).isEqualTo(1);
        assertThat(payload.sql()).isNull();
    }

    @Test
    void ask_blankQuestion_doesNotCallTheService() {
        assertThatThrownBy(() -> tools.ask("  ", null, null, null, null)).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_REQUEST");
        assertThat(service.calls).isZero();
    }

    @Test
    void ask_serviceFailure_propagates() {
        service.toThrow = new NabehException("INVALID_SQL", "The generated SQL could not be executed");

        assertThatThrownBy(() -> tools.ask("revenue", null, null, null, null)).isInstanceOf(NabehException.class)
                .hasMessage("The generated SQL could not be executed");
    }

    @Test
    void ask_omittedMaxRows_usesDefaultOf100() {
        NabehMcpProperties defaults = new NabehMcpProperties();
        assertThat(defaults.getMaxPreviewRows()).isEqualTo(100);
        tools = new NabehMcpTools(service, model, new SanitizedSchemaFactory(), resolver, defaults, null, null);
        service.result = result(3);

        AskToolResult payload = tools.ask("revenue", null, null, null, null);

        assertThat(payload.rows()).hasSize(3);
        assertThat(payload.truncated()).isFalse();
    }

    @Test
    void ask_requestedMaxRows_limitsThePreview() {
        properties.setMaxPreviewRows(100);
        service.result = result(3);

        AskToolResult payload = tools.ask("revenue", null, null, 1, null);

        assertThat(payload.rows()).hasSize(1);
        assertThat(payload.rowCount()).isEqualTo(3);
        assertThat(payload.truncated()).isTrue();
        assertThat(payload.warnings()).contains("Showing 1 of 3 rows.");
    }

    @Test
    void ask_clampsPreviewToPipelineMaxRows() {
        NabehProperties nabehProperties = new NabehProperties();
        nabehProperties.getQuery().setMaxRows(1);
        properties.setMaxPreviewRows(20);
        tools = new NabehMcpTools(service, model, new SanitizedSchemaFactory(), resolver, properties, nabehProperties,
                null);
        service.result = result(3);

        AskToolResult payload = tools.ask("revenue", null, null, null, null);

        assertThat(payload.rows()).hasSize(1);
        assertThat(payload.truncated()).isTrue();
    }

    @Test
    void explainSchema_indexOmitsDeniedColumnsAndSql() {
        ExplainSchemaResult index = tools.explainSchema(null, null);

        assertThat(index.tables()).isNotNull();
        assertThat(index.tables()).extracting(ExplainSchemaResult.TableIndex::name).contains("customers", "payroll");
        assertThat(index.tables().get(0).columnNames()).contains("name").doesNotContain("password_hash");
        assertThat(index.verifiedQuestions()).contains("Show customers");
        assertThat(index.verifiedQueries()).isNull();
        assertThat(index.columns()).isNull();
        assertThat(index.toString()).doesNotContain("password_hash").doesNotContain("SELECT");
    }

    @Test
    void explainSchema_detailIncludesSamplesAndTableSql() {
        ExplainSchemaResult detail = tools.explainSchema("Customers", null);

        assertThat(detail.tables()).isNull();
        assertThat(detail.table()).isEqualTo("customers");
        assertThat(detail.columns()).extracting(SemanticColumn::name).contains("name").doesNotContain("password_hash");
        assertThat(detail.columns()).filteredOn(column -> column.name().equals("name"))
                .allSatisfy(column -> assertThat(column.samples()).contains("Ahmed"));
        assertThat(detail.verifiedQueries()).extracting(SemanticVerifiedQuery::sql)
                .contains("SELECT name FROM customers").doesNotContain("SELECT password_hash FROM customers");
        assertThat(detail.toString()).doesNotContain("salary");
    }

    @Test
    void explainSchema_unknownTable_doesNotDumpOtherColumns() {
        assertThatThrownBy(() -> tools.explainSchema("missing", null)).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "UNKNOWN_TABLE").hasMessageContaining("missing")
                .hasMessageNotContaining("salary");
    }

    @Test
    void unauthenticated_doesNotCallServiceOrFactory() {
        SanitizedSchemaFactory factory = mock(SanitizedSchemaFactory.class);
        tools = new NabehMcpTools(service, model, factory, resolver, properties, null, new SimpleMeterRegistry());
        when(resolver.resolve(any())).thenThrow(new UnauthenticatedException("Authentication required"));

        assertThatThrownBy(() -> tools.ask("revenue", null, null, null, null))
                .isInstanceOf(UnauthenticatedException.class);
        assertThatThrownBy(() -> tools.explainSchema(null, null)).isInstanceOf(UnauthenticatedException.class);

        assertThat(service.calls).isZero();
        verify(factory, never()).build(any());
    }

    @Test
    void ask_omittedSynthesizeAnswer_defaultsToFalseAndRecordsTheRequest() {
        service.result = result(1);

        tools.ask("revenue", null, null, null, null);

        assertThat(service.lastRequest.synthesizeAnswer()).isFalse();
    }

    @Test
    void ask_synthesizeAnswerOverrideIsCarriedThrough() {
        service.result = result(1);

        tools.ask("revenue", null, null, null, "true", null);

        assertThat(service.lastRequest.synthesizeAnswer()).isTrue();
    }

    @Test
    void ask_explicitTrueWhileOperatorDisabledAnswers_failsBeforeTheService() {
        NabehProperties nabehProperties = new NabehProperties();
        nabehProperties.getAnswer().setEnabled(false);
        tools = new NabehMcpTools(service, model, new SanitizedSchemaFactory(), resolver, properties, nabehProperties,
                null);

        assertThatThrownBy(() -> tools.ask("revenue", null, null, null, "true", null))
                .isInstanceOf(NabehException.class).hasFieldOrPropertyWithValue("errorCode", "ANSWER_FORCED_OFF");
        assertThat(service.calls).isZero();
    }

    @Test
    void getSchema_filtersTablesAndVerifiedQueriesAndKeepsTheCatalogVersion() {
        SanitizedSchemaResponse full = new SanitizedSchemaFactory().build(model);

        SanitizedSchemaResponse filtered = tools.getSchema("customers", null);

        assertThat(filtered.tables()).extracting(SanitizedTableDto::name).containsExactly("customers");
        assertThat(filtered.verifiedQueries()).extracting(SemanticVerifiedQuery::question)
                .containsExactly("Show customers");
        assertThat(filtered.schemaVersion()).isEqualTo(full.schemaVersion()).isNotBlank();
    }

    @Test
    void getSchema_unknownTableSuggestsCloseNames() {
        assertThatThrownBy(() -> tools.getSchema("customerz", null)).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "UNKNOWN_TABLE").hasMessageContaining("customers");
    }

    @Test
    void searchSchema_withoutLinker_usesKeywordFallback() {
        SearchSchemaResult result = tools.searchSchema("customer accounts", 5, null);

        assertThat(result.matches()).isNotEmpty();
        assertThat(result.matches().get(0).table()).isEqualTo("customers");
        assertThat(result.schemaVersion()).isNotBlank();
    }

    @Test
    void runSql_truncatesThePreviewButKeepsTheExecutedRowCount() {
        FakeRunner runner = new FakeRunner();
        runner.result = runResult(3);
        tools = toolsWithRunner(runner);

        RunSqlToolResult payload = tools.runSql("SELECT 1", "false", null, null);

        assertThat(runner.lastRequest.sql()).isEqualTo("SELECT 1");
        assertThat(runner.lastRequest.dryRun()).isFalse();
        assertThat(payload.rows()).hasSize(2);
        assertThat(payload.rowCount()).isEqualTo(3);
        assertThat(payload.truncated()).isTrue();
        assertThat(payload.sql()).isEqualTo("SELECT 1");
    }

    @Test
    void runSql_dryRunIsCarriedThroughAndReturnsNoRows() {
        FakeRunner runner = new FakeRunner();
        runner.result = new SqlRunResult("SELECT 1", true, 5L, List.of(), List.of(), 0, List.of());
        tools = toolsWithRunner(runner);

        RunSqlToolResult payload = tools.runSql("SELECT 1", "true", null, null);

        assertThat(runner.lastRequest.dryRun()).isTrue();
        assertThat(payload.dryRun()).isTrue();
        assertThat(payload.estimatedRows()).isEqualTo(5L);
        assertThat(payload.rows()).isEmpty();
    }

    private NabehMcpTools toolsWithRunner(SqlRunnerService runner) {
        return new NabehMcpTools(service, runner, model, new SanitizedSchemaFactory(), resolver, properties, null, null,
                null, null, null, null);
    }

    private static QueryResult result(int rows) {
        List<Map<String, Object>> data = new ArrayList<>();
        for (int i = 0; i < rows; i++) {
            data.add(Map.of("n", i));
        }
        return new QueryResult("SELECT 1", "because", "two", "en", List.of(new ColumnMeta("n", "integer", 10, false)),
                data, rows, Map.of(Stage.EXECUTE, 4L), List.of("kept"));
    }

    private static SqlRunResult runResult(int rows) {
        List<Map<String, Object>> data = new ArrayList<>();
        for (int i = 0; i < rows; i++) {
            data.add(Map.of("n", i));
        }
        return new SqlRunResult("SELECT 1", false, null, List.of(new ColumnMeta("n", "integer", 10, false)), data, rows,
                List.of());
    }

    private static SemanticModel model() {
        SemanticTable customers = new SemanticTable("customers", "Customer accounts", List.of("عملاء"),
                List.of("password_hash"),
                List.of(new SemanticColumn("name", "varchar", false, "Full name", null, List.of("Ahmed"), null),
                        new SemanticColumn("password_hash", "varchar", false, "Secret hash", null, List.of("abc"),
                                null)),
                List.of());
        SemanticTable payroll = new SemanticTable("payroll", "Pay", List.of(), List.of(),
                List.of(new SemanticColumn("salary", "integer", false, "Pay", null, null, null)), List.of());
        return new SemanticModel(1, "freight", "mysql", List.of(customers, payroll),
                List.of(new SemanticVerifiedQuery("Show customers", "SELECT name FROM customers"),
                        new SemanticVerifiedQuery("Leak", "SELECT password_hash FROM customers")),
                List.of(new SemanticBusinessTerm("active_shipper", List.of(), "A customer with an open account")),
                new SemanticSettings(10, 100));
    }

    private static final class FakeService implements NabehService {
        private int calls;
        private AskRequest lastRequest;
        private CallerScope lastScope;
        private QueryResult result;
        private RuntimeException toThrow;

        @Override
        public QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
                QueryCancellation cancellation) {
            calls++;
            lastRequest = request;
            lastScope = scope;
            eventConsumer.accept(StageEvent.started(Stage.PLAN, "Planning"));
            if (toThrow != null) {
                throw toThrow;
            }
            return result;
        }
    }

    private static final class FakeRunner implements SqlRunnerService {
        private SqlRunRequest lastRequest;
        private SqlRunResult result;

        @Override
        public SqlRunResult runSql(SqlRunRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
                QueryCancellation cancellation) {
            lastRequest = request;
            eventConsumer.accept(StageEvent.started(Stage.VALIDATE, "Validating"));
            return result;
        }
    }
}
