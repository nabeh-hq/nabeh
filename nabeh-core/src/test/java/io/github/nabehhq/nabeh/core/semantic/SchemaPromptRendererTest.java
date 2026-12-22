package io.github.nabehhq.nabeh.core.semantic;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.nabehhq.nabeh.core.semantic.linking.SchemaPromptSelection;
import io.github.nabehhq.nabeh.core.semantic.linking.SelectionMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SchemaPromptRendererTest {

    private SchemaPromptRenderer renderer;
    private Clock fixedClock;

    @BeforeEach
    void setUp() {
        fixedClock = Clock.fixed(Instant.parse("2026-10-18T12:30:00Z"), ZoneId.of("UTC"));
        renderer = new SchemaPromptRenderer(fixedClock);
    }

    @Test
    void constructor_withNullClock_throwsNpe() {
        assertThatThrownBy(() -> new SchemaPromptRenderer(null)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("clock");
    }

    @Test
    void render_withNullModel_throwsNpe() {
        assertThatThrownBy(() -> renderer.render(null)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("model");
    }

    @Test
    void renderTemporalContext_withValidTimezone_formatsCorrectly() {
        String temporalRiyadh = renderer.renderTemporalContext("Asia/Riyadh"); // UTC+3
        assertThat(temporalRiyadh).contains("2026-10-18 15:30:00");
        assertThat(temporalRiyadh).contains("Current Date: `2026-10-18`");
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "   ", "Invalid/Timezone_Name" })
    void renderTemporalContext_withBlankOrInvalidTimezone_fallsBackToUtc(String invalidTz) {
        String temporal = renderer.renderTemporalContext(invalidTz);
        assertThat(temporal).contains("2026-10-18 12:30:00 UTC");
        assertThat(temporal).contains("Current Date: `2026-10-18`");
    }

    @Test
    void renderTemporalContext_withNullTimezone_defaultsToUtc() {
        String temporal = renderer.renderTemporalContext(null);
        assertThat(temporal).contains("2026-10-18 12:30:00 UTC");
        assertThat(temporal).contains("Current Date: `2026-10-18`");
    }

    @Test
    void render_omitsTemporalContext_forPromptCacheStability() {
        SemanticModel model = createModel("postgres");
        String prompt = renderer.render(model);

        assertThat(prompt).doesNotContain("Current Timestamp");
        assertThat(prompt).doesNotContain("Current Date");
        assertThat(prompt).doesNotContain("### 7. TEMPORAL CONTEXT");
        assertThat(prompt).contains("Target SQL Dialect: `POSTGRES`");
    }

    @Test
    void render_appendsPostgresCheatSheet() {
        SemanticModel model = createModel("postgresql");
        String prompt = renderer.render(model);

        assertThat(prompt).contains("Target SQL Dialect: `POSTGRESQL`").contains("date_trunc('month', <date_column>)")
                .contains("column ILIKE '%value%'").contains("LIMIT n");
    }

    @Test
    void render_appendsMysqlCheatSheet() {
        SemanticModel model = createModel("mysql");
        String prompt = renderer.render(model);

        assertThat(prompt).contains("Target SQL Dialect: `MYSQL`").contains("CURDATE()")
                .contains("DATE_SUB(NOW(), INTERVAL 30 DAY)").contains("DATE_FORMAT(<date_column>, '%Y-%m')")
                .contains("Never invent column names");
    }

    @Test
    void render_appendsSqlServerCheatSheet() {
        SemanticModel model = createModel("sqlserver");
        String prompt = renderer.render(model);

        assertThat(prompt).contains("Target SQL Dialect: `SQLSERVER`").contains("CAST(GETDATE() AS DATE)")
                .contains("DATEADD(day, -30, GETDATE())").contains("TOP n");
    }

    @Test
    void render_appendsOracleCheatSheet() {
        SemanticModel model = createModel("oracle");
        String prompt = renderer.render(model);

        assertThat(prompt).contains("Target SQL Dialect: `ORACLE`").contains("TRUNC(SYSDATE)")
                .contains("UPPER(column) LIKE UPPER('%value%')").contains("FETCH FIRST n ROWS ONLY");
    }

    @Test
    void render_appendsH2GenericCheatSheet() {
        SemanticModel model = createModel("h2");
        String prompt = renderer.render(model);

        assertThat(prompt).contains("Target SQL Dialect: `H2`").contains("DATEADD('day', -30, CURRENT_DATE)")
                .contains("LOWER(column) LIKE LOWER('%value%')");
    }

    @Test
    void render_rendersCompleteSchemaWithRulesAndOmitsDeniedColumns() {
        SemanticColumn pkCol = new SemanticColumn("id", "integer", true, "Order ID", null, null, null);
        SemanticColumn statusCol = new SemanticColumn("status", "varchar", false, "Status", List.of("NEW", "PAID"),
                null, null);
        SemanticColumn cityCol = new SemanticColumn("city", "varchar", false, "Destination", null,
                List.of("Cairo", "Alexandria"), null);
        SemanticColumn amountCol = new SemanticColumn("amount", "decimal", false, "Amount", null, null, "EGP");
        SemanticColumn secretCol = new SemanticColumn("secret_hash", "varchar", false, "Secret password", null, null,
                null);

        SemanticJoin join = new SemanticJoin("order_items", "one-to-many", "orders.id = order_items.order_id");

        SemanticTable table = new SemanticTable("orders", "Store orders", List.of("sales", "purchases"),
                List.of("secret_hash"), List.of(pkCol, statusCol, cityCol, amountCol, secretCol), List.of(join));

        SemanticBusinessTerm term = new SemanticBusinessTerm("revenue", List.of("income", "sales"),
                "SUM of total_amount for PAID orders");

        SemanticVerifiedQuery vq = new SemanticVerifiedQuery("How much paid in Cairo?",
                "SELECT SUM(amount) FROM orders WHERE status = 'PAID' AND city = 'Cairo'");

        SemanticModel model = new SemanticModel(1, "retail_db", "postgres", List.of(table), List.of(vq), List.of(term),
                new SemanticSettings(25, 250));

        String prompt = renderer.render(model);

        // Safety rules and limits
        assertThat(prompt).contains("Default result limit is 25 rows; maximum allowed limit is 250 rows.")
                .contains("Target Catalog: `retail_db`").contains("### 2. LANGUAGE & DATA STORAGE RULES")
                .contains("### 3. SAFETY & QUERY CONSTRAINTS");

        // Table metadata
        assertThat(prompt).contains("#### Table: `orders`").contains("Description: Store orders")
                .contains("Synonyms / Business names: sales, purchases").contains("- `id` (integer) [PK] - Order ID")
                .contains("- `status` (varchar) - Status | Allowed values: [NEW, PAID]")
                .contains("- `city` (varchar) - Destination | Sample values (English): [\"Cairo\", \"Alexandria\"]")
                .contains("- `amount` (decimal) - Amount | Unit: EGP").doesNotContain("secret_hash"); // Denied column
                                                                                                      // omitted

        // Relationships
        assertThat(prompt).contains("Relationships / Joins:")
                .contains("- Join with `order_items` (one-to-many): `orders.id = order_items.order_id`");

        // Glossary
        assertThat(prompt).contains("### 5. BUSINESS GLOSSARY & CALCULATIONS")
                .contains("- **revenue** (aka income, sales): SUM of total_amount for PAID orders");

        // Verified Queries
        assertThat(prompt).contains("### 6. VERIFIED QUERY EXAMPLES").contains("Question: \"How much paid in Cairo?\"")
                .contains("SELECT SUM(amount) FROM orders WHERE status = 'PAID' AND city = 'Cairo'");
    }

    @Test
    void render_delegatesToSelectionFull_withExactByteEquality() {
        SemanticColumn pkCol = new SemanticColumn("id", "integer", true, "Order ID", null, null, null);
        SemanticTable table = new SemanticTable("orders", "Orders", List.of(), List.of(), List.of(pkCol), List.of());
        SemanticModel model = new SemanticModel(1, "cat", "postgres", List.of(table), List.of(), List.of(),
                new SemanticSettings(10, 100));

        String fromRender = renderer.render(model);
        String fromFull = renderer.render(model, SchemaPromptSelection.full(model));

        assertThat(fromRender).isEqualTo(fromFull);
    }

    @Test
    void render_withLinkedSelection_omitsUnselectedTablesAndJoinToUnselectedTable_andAddsCatalogIndex() {
        SemanticColumn oId = new SemanticColumn("id", "integer", true, "Order ID", null, null, null);
        SemanticColumn oCustId = new SemanticColumn("customer_id", "integer", false, "Cust FK", null, null, null);
        SemanticJoin joinToCust = new SemanticJoin("customers", "many-to-one", "orders.customer_id = customers.id");
        SemanticJoin joinToSupp = new SemanticJoin("suppliers", "many-to-one", "orders.supplier_id = suppliers.id");
        SemanticTable orders = new SemanticTable("orders", "Orders", List.of(), List.of(), List.of(oId, oCustId),
                List.of(joinToCust, joinToSupp));

        SemanticColumn cId = new SemanticColumn("id", "integer", true, "Customer ID", null, null, null);
        SemanticColumn cCity = new SemanticColumn("city", "varchar", false, "City", null, List.of("Cairo"), null);
        SemanticColumn cPass = new SemanticColumn("password_hash", "varchar", false, "Pass", null, null, null);
        SemanticTable customers = new SemanticTable("customers", "Customer profiles", List.of(),
                List.of("password_hash"), List.of(cId, cCity, cPass), List.of());

        SemanticColumn sId = new SemanticColumn("id", "integer", true, "Supplier ID", null, null, null);
        SemanticTable suppliers = new SemanticTable("suppliers", "Suppliers directory", List.of(), List.of(),
                List.of(sId), List.of());

        SemanticModel model = new SemanticModel(1, "test_cat", "postgres", List.of(orders, customers, suppliers),
                List.of(), List.of(), new SemanticSettings(10, 100));

        // Selection includes orders and customers (bridge), suppliers is unexpanded (catalog index)
        SchemaPromptSelection selection = new SchemaPromptSelection(SelectionMode.LINKED,
                Map.of("orders", List.of("id", "customer_id"), "customers", List.of("id", "city")), Set.of("customers"), // bridge
                List.of(), List.of(), List.of("suppliers"), 0, Set.of(), Set.of(), Map.of(), false);

        String prompt = renderer.render(model, selection);

        // Sections 1-3 present
        assertThat(prompt).contains("### 1. ENVIRONMENT & DIALECT CONTEXT")
                .contains("### 2. LANGUAGE & DATA STORAGE RULES").contains("### 3. SAFETY & QUERY CONSTRAINTS");

        // Expanded tables present
        assertThat(prompt).contains("#### Table: `orders`");
        assertThat(prompt).contains("#### Table: `customers`");

        // Bridge table includes non-key column
        assertThat(prompt).contains("- `city` (varchar) - City | Sample values (English): [\"Cairo\"]");

        // Denied column omitted
        assertThat(prompt).doesNotContain("password_hash");

        // Join to customers is included (both ends expanded)
        assertThat(prompt).contains("- Join with `customers` (many-to-one): `orders.customer_id = customers.id`");

        // Join to suppliers is omitted (suppliers is unexpanded)
        assertThat(prompt).doesNotContain("Join with `suppliers`");

        // Suppliers is in catalog index
        assertThat(prompt).contains("### 4b. OTHER TABLES (names only — columns not shown)")
                .contains("- `suppliers`: Suppliers directory");
    }

    @Test
    void render_compactSelection_includesVerifiedQuerySql() {
        SemanticColumn pkCol = new SemanticColumn("id", "integer", true, "Order ID", null, null, null);
        SemanticTable table = new SemanticTable("orders", "Orders", List.of(), List.of(), List.of(pkCol), List.of());
        SemanticVerifiedQuery vq = new SemanticVerifiedQuery("What is total freight revenue in Cairo?",
                "SELECT SUM(amount) FROM orders WHERE city = 'Cairo'");
        SemanticModel model = new SemanticModel(1, "cat", "mysql", List.of(table), List.of(vq), List.of(),
                new SemanticSettings(10, 100));

        SchemaPromptSelection selection = new SchemaPromptSelection(SelectionMode.COMPACT,
                Map.of("orders", List.of("id")), Set.of(), List.of(),
                List.of("What is total freight revenue in Cairo?"), List.of(), 0, Set.of(), Set.of("orders"), Map.of(),
                false);

        String prompt = renderer.render(model, selection);

        assertThat(prompt).contains("### 6. VERIFIED QUERY EXAMPLES")
                .contains("What is total freight revenue in Cairo?")
                .contains("SELECT SUM(amount) FROM orders WHERE city = 'Cairo'");
    }

    @Test
    void render_budgetTrim_dropsCatalogDescriptionsAndNonHitSamplesBeforeDenseHitSamples() {
        SemanticColumn cId = new SemanticColumn("id", "integer", true, "Order ID", null, null, null);
        SemanticColumn cDense = new SemanticColumn("city", "varchar", false, "Customer city", null, List.of("Cairo"),
                null);
        SemanticColumn cNonHit = new SemanticColumn("status", "varchar", false, "Order status", List.of("NEW", "PAID"),
                List.of("SampleStatus"), null);

        SemanticTable orders = new SemanticTable("orders", "Orders", List.of(), List.of(),
                List.of(cId, cDense, cNonHit), List.of());
        SemanticTable other = new SemanticTable("other",
                "Very long other table description that takes up some character budget", List.of(), List.of(),
                List.of(), List.of());

        SemanticModel model = new SemanticModel(1, "cat", "postgres", List.of(orders, other), List.of(), List.of(),
                new SemanticSettings(10, 100));

        // Set maxPromptChars to a tight budget (e.g. 1500)
        SchemaPromptRenderer tightRenderer = new SchemaPromptRenderer(fixedClock, 1500);

        SchemaPromptSelection selection = new SchemaPromptSelection(SelectionMode.LINKED,
                Map.of("orders", List.of("id", "city", "status")), Set.of(), List.of(), List.of(), List.of("other"), 0,
                Set.of("orders.city"), // dense column
                Set.of(), Map.of(), false);

        String prompt = tightRenderer.render(model, selection);

        // Budget trim was triggered
        assertThat(selection.isTrimmed()).isTrue();
        assertThat(prompt).contains("Note: schema context was trimmed to fit the prompt budget.");

        // Dense sample is preserved while catalog description was dropped
        assertThat(prompt).contains("Cairo");
        assertThat(prompt).contains("- `other`\n"); // description dropped, name kept
        assertThat(prompt).doesNotContain("Very long other table description");
    }

    private SemanticModel createModel(String dialect) {
        return new SemanticModel(1, "test_catalog", dialect, List.of(), List.of(), List.of(),
                new SemanticSettings(10, 100));
    }

    @Test
    void render_progressiveBudgetTrimming_demotesLowScoreTablesAndBridgesAndCatalogOverflow() {
        assertThatThrownBy(() -> new SchemaPromptRenderer(fixedClock, 999))
                .isInstanceOf(IllegalArgumentException.class);

        SemanticColumn oId = new SemanticColumn("id", "integer", true, "Primary key of orders", null, null, null);
        SemanticColumn oCity = new SemanticColumn("city", "varchar", false,
                "Long description of city column for budget testing", List.of("CAIRO", "ALEX"),
                List.of("CairoSample1", "AlexSample2"), "text");
        SemanticTable orders = new SemanticTable("orders", "Orders table with detailed description",
                List.of("purchases"), List.of(), List.of(oId, oCity),
                List.of(new SemanticJoin("customers", "many-to-one", "orders.id = customers.id")));

        SemanticColumn cId = new SemanticColumn("id", "integer", true, "Customer ID", null, null, null);
        SemanticColumn cNotes = new SemanticColumn("notes", "varchar", false,
                "Very long non-hit column description that should be trimmed under tight prompt budgets",
                List.of("A", "B"), List.of("SampleNote1", "SampleNote2"), null);
        SemanticTable customers = new SemanticTable("customers", "Customer bridge table description", List.of(),
                List.of(), List.of(cId, cNotes), List.of());

        SemanticColumn sId = new SemanticColumn("id", "integer", true, "Supplier ID", null, null, null);
        SemanticTable suppliers = new SemanticTable("suppliers",
                "Low score non-structural table that gets demoted to catalog index", List.of(), List.of(), List.of(sId),
                List.of());

        List<SemanticTable> tables = new ArrayList<>(List.of(orders, customers, suppliers));
        List<String> catalogIndexNames = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            String tName = "extra_table_" + i;
            tables.add(new SemanticTable(tName, "Extra table description number " + i, List.of(), List.of(),
                    List.of(new SemanticColumn("id", "integer", true, "ID", null, null, null)), List.of()));
            catalogIndexNames.add(tName);
        }

        SemanticVerifiedQuery vq1 = new SemanticVerifiedQuery("First verified question?",
                "SELECT id, city FROM orders WHERE city = 'CAIRO'");
        SemanticVerifiedQuery vq2 = new SemanticVerifiedQuery("Second verified question?",
                "SELECT id, city FROM orders WHERE city = 'ALEX'");

        SemanticModel model = new SemanticModel(1, "cat", "postgres", tables, List.of(vq1, vq2),
                List.of(new SemanticBusinessTerm("gmv", List.of(), "Gross merchandise value")),
                new SemanticSettings(10, 100));

        SchemaPromptSelection selection = new SchemaPromptSelection(SelectionMode.LINKED,
                Map.of("orders", List.of("id", "city"), "customers", List.of("id", "notes"), "suppliers",
                        List.of("id")),
                Set.of("customers"), List.of("gmv"), List.of("First verified question?", "Second verified question?"),
                catalogIndexNames, 5, Set.of("orders.city"), Set.of("orders"),
                Map.of("orders", 1.0, "suppliers", 0.2, "customers", 0.1), false);

        // Floor budget (1000 chars) exercises all progressive trim stages (stages 1..8)
        SchemaPromptRenderer minRenderer = new SchemaPromptRenderer(fixedClock, 1000);
        String floorPrompt = minRenderer.render(model, selection);

        assertThat(selection.isTrimmed()).isTrue();
        assertThat(floorPrompt).doesNotContain("#### Table: `suppliers`"); // demoted in stage 6
        assertThat(floorPrompt).doesNotContain("#### Table: `customers`"); // bridge demoted in stage 7
        assertThat(floorPrompt).doesNotContain("SELECT id, city FROM orders WHERE city = 'ALEX'"); // VQ2 SQL dropped in
                                                                                                   // stage 5
        assertThat(floorPrompt).contains("more tables not listed"); // stage 2 catalog cap + remaining count
    }
}
