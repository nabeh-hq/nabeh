package io.github.nabehhq.nabeh.core.semantic.linking;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticJoin;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaSelectionPlannerTest {

    private SemanticModel model;
    private Map<String, SchemaFragment> catalog;

    @BeforeEach
    void setUp() {
        SemanticColumn ordersId = new SemanticColumn("id", "integer", true, "Order ID", null, null, null);
        SemanticColumn ordersCustId = new SemanticColumn("customer_id", "integer", false, "FK to customer", null, null,
                null);
        SemanticColumn ordersStatus = new SemanticColumn("status", "varchar", false, "Order status",
                List.of("NEW", "PAID"), null, null);
        SemanticTable orders = new SemanticTable("orders", "Store orders", List.of("sales", "purchases"), List.of(),
                List.of(ordersId, ordersCustId, ordersStatus),
                List.of(new SemanticJoin("customers", "many-to-one", "orders.customer_id = customers.id"),
                        new SemanticJoin("order_items", "one-to-many", "orders.id = order_items.order_id")));

        SemanticColumn custId = new SemanticColumn("id", "integer", true, "Customer ID", null, null, null);
        SemanticColumn custName = new SemanticColumn("name", "varchar", false, "Customer name", null, null, null);
        SemanticColumn custCity = new SemanticColumn("city", "varchar", false, "Customer city", null, List.of("Cairo"),
                null);
        SemanticColumn custSecret = new SemanticColumn("secret_hash", "varchar", false, "Secret password", null, null,
                null);
        SemanticTable customers = new SemanticTable("customers", "Customer profiles", List.of("clients"),
                List.of("secret_hash"), List.of(custId, custName, custCity, custSecret), List.of());

        SemanticColumn itemsId = new SemanticColumn("id", "integer", true, "Item ID", null, null, null);
        SemanticColumn itemsOrderId = new SemanticColumn("order_id", "integer", false, "FK to order", null, null, null);
        SemanticColumn itemsProdId = new SemanticColumn("product_id", "integer", false, "FK to product", null, null,
                null);
        SemanticTable orderItems = new SemanticTable("order_items", "Line items for orders", List.of(), List.of(),
                List.of(itemsId, itemsOrderId, itemsProdId),
                List.of(new SemanticJoin("products", "many-to-one", "order_items.product_id = products.id")));

        SemanticColumn prodId = new SemanticColumn("id", "integer", true, "Product ID", null, null, null);
        SemanticColumn prodName = new SemanticColumn("name", "varchar", false, "Product name", null, null, null);
        SemanticTable products = new SemanticTable("products", "Products catalog", List.of("goods"), List.of(),
                List.of(prodId, prodName),
                List.of(new SemanticJoin("categories", "many-to-one", "products.category_id = categories.id")));

        SemanticColumn catId = new SemanticColumn("id", "integer", true, "Category ID", null, null, null);
        SemanticColumn catName = new SemanticColumn("name", "varchar", false, "Category name", null, null, null);
        SemanticTable categories = new SemanticTable("categories", "Product merchandise categories", List.of(),
                List.of(), List.of(catId, catName), List.of());

        SemanticColumn supId = new SemanticColumn("id", "integer", true, "Supplier ID", null, null, null);
        SemanticColumn supName = new SemanticColumn("name", "varchar", false, "Supplier name", null, null, null);
        SemanticTable suppliers = new SemanticTable("suppliers", "Product suppliers", List.of(), List.of(),
                List.of(supId, supName), List.of());

        SemanticColumn auditId = new SemanticColumn("id", "integer", true, "Audit ID", null, null, null);
        SemanticColumn auditAction = new SemanticColumn("action", "varchar", false, "Action", null, null, null);
        SemanticTable auditLogs = new SemanticTable("audit_logs", "Security audit logs", List.of(), List.of(),
                List.of(auditId, auditAction), List.of());

        SemanticBusinessTerm termRevenue = new SemanticBusinessTerm("revenue", List.of("gross_revenue"),
                "SUM(orders.amount) for completed transactions");

        SemanticVerifiedQuery vq1 = new SemanticVerifiedQuery("Top customers in Cairo",
                "SELECT customers.name FROM customers WHERE city = 'Cairo'");
        SemanticVerifiedQuery vq2 = new SemanticVerifiedQuery("Orders by status",
                "SELECT status, count(*) FROM orders GROUP BY status");
        SemanticVerifiedQuery vq3 = new SemanticVerifiedQuery("Supplier products",
                "SELECT suppliers.name FROM suppliers");

        model = new SemanticModel(1, "test_catalog", "postgres",
                List.of(orders, customers, orderItems, products, categories, suppliers, auditLogs),
                List.of(vq1, vq2, vq3), List.of(termRevenue), new SemanticSettings(25, 250));

        List<SchemaFragment> frags = SchemaFragmentFactory.createFragments(model);
        catalog = frags.stream().collect(Collectors.toMap(SchemaFragment::id, f -> f));
    }

    @Test
    void keywordScore_beatsHigherRankedUnrelatedDenseHit_whenCapsBind() {
        // Option maxTables = 1
        PlannerOptions options = new PlannerOptions(1, 0, 10, 2, 2, 2, 2, 0, true, 40, 12, 16000);

        // Dense hit for 'suppliers' with high score 0.99
        String supTableId = SchemaFragmentFactory.buildId("test_catalog", SchemaFragmentKind.TABLE, "suppliers", "-",
                "-");
        List<ScoredFragment> denseHits = List.of(new ScoredFragment(supTableId, 0.99));

        // Question matches 'orders' via synonym 'sales' (score 1.0)
        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model, "Show me recent sales", "",
                List.of(), denseHits, catalog, SelectionMode.LINKED, options);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);

        // Keyword hit 'orders' must win over dense-only 'suppliers'
        assertThat(selection.selectedTableNames()).containsExactly("orders");
    }

    @Test
    void joinClosure_isUndirected_andBridgeRankingPrefersDenseHitLeaf() {
        // orders joins to order_items, order_items joins to products, products joins to categories.
        // If categories is selected and joinHops=1, products (its parent) should be found via undirected edge.
        PlannerOptions options = new PlannerOptions(1, 1, 10, 2, 2, 2, 2, 1, true, 40, 12, 16000);

        String catFragId = SchemaFragmentFactory.buildId("test_catalog", SchemaFragmentKind.TABLE, "categories", "-",
                "-");
        String prodFragId = SchemaFragmentFactory.buildId("test_catalog", SchemaFragmentKind.COLUMN, "products", "name",
                "-");

        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model, "category check", "",
                List.of(), List.of(new ScoredFragment(catFragId, 0.9), new ScoredFragment(prodFragId, 0.7)), catalog,
                SelectionMode.LINKED, options);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);

        assertThat(selection.selectedTableNames()).contains("categories");
        // Bridge table products joined via undirected edge and selected as bridge
        assertThat(selection.structuralBridgeTables()).contains("products");
    }

    @Test
    void bridgeTable_includesDocumentedNonKeyFilterColumn() {
        // customers is pulled as a bridge for orders
        PlannerOptions options = new PlannerOptions(1, 1, 10, 2, 2, 2, 2, 1, true, 40, 12, 16000);

        String ordersId = SchemaFragmentFactory.buildId("test_catalog", SchemaFragmentKind.TABLE, "orders", "-", "-");

        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model, "order list", "",
                List.of(), List.of(new ScoredFragment(ordersId, 0.9)), catalog, SelectionMode.LINKED, options);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);

        assertThat(selection.structuralBridgeTables()).contains("customers");
        List<String> customerCols = selection.selectedColumnsByTable().get("customers");
        assertThat(customerCols).contains("id", "city", "name");
        assertThat(customerCols).doesNotContain("secret_hash"); // denied column
    }

    @Test
    void topVerifiedQuery_pullsTable_thirdExampleDoesNot() {
        // maxVerifiedQueryPulls = 2, maxTables = 3
        PlannerOptions options = new PlannerOptions(3, 0, 10, 2, 3, 2, 2, 0, true, 40, 12, 16000);

        String vq1Id = SchemaFragmentFactory.buildId("test_catalog", SchemaFragmentKind.VERIFIED_QUERY, "-", "-",
                SchemaFragmentFactory.sha256Hex16("Top customers in Cairo"));
        String vq2Id = SchemaFragmentFactory.buildId("test_catalog", SchemaFragmentKind.VERIFIED_QUERY, "-", "-",
                SchemaFragmentFactory.sha256Hex16("Orders by status"));
        String vq3Id = SchemaFragmentFactory.buildId("test_catalog", SchemaFragmentKind.VERIFIED_QUERY, "-", "-",
                SchemaFragmentFactory.sha256Hex16("Supplier products"));

        // Score vq1 highest, vq2 second, vq3 third
        List<ScoredFragment> denseHits = List.of(new ScoredFragment(vq1Id, 0.95), new ScoredFragment(vq2Id, 0.90),
                new ScoredFragment(vq3Id, 0.85));

        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model, "Generic question", "",
                List.of(), denseHits, catalog, SelectionMode.LINKED, options);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);

        // vq1 pulls customers, vq2 pulls orders. vq3 is ranked 3rd (exceeds pull cap of 2), so suppliers is NOT pulled
        assertThat(selection.selectedTableNames()).contains("customers", "orders");
        assertThat(selection.selectedTableNames()).doesNotContain("suppliers");
    }

    @Test
    void historySql_forceIncludesTable() {
        PlannerOptions options = new PlannerOptions(2, 0, 10, 2, 2, 2, 2, 0, true, 40, 12, 16000);

        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model,
                "and what about Alexandria?", "", List.of("SELECT id, city FROM customers WHERE city = 'Cairo'"),
                List.of(), catalog, SelectionMode.LINKED, options);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);

        assertThat(selection.selectedTableNames()).contains("customers");
    }

    @Test
    void repairExpand_addsKnownColumnTable_andRejectsTableNotAllowed() {
        PlannerOptions options = new PlannerOptions(1, 0, 10, 2, 2, 2, 2, 0, true, 40, 12, 16000);

        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model, "Show orders", "",
                List.of(), List.of(), catalog, SelectionMode.LINKED, options);
        SchemaPromptSelection initial = SchemaSelectionPlanner.plan(input);
        assertThat(initial.selectedTableNames()).containsExactly("orders");
        assertThat(initial.catalogIndexTableNames()).contains("customers");

        // Expand with a known column "city" (belongs to customers) and an unknown token "imaginary_table"
        SchemaPromptSelection expanded = SchemaSelectionPlanner.expand(initial, Set.of("city", "imaginary_table"),
                model, options);

        assertThat(expanded.selectedTableNames()).contains("orders", "customers");
        assertThat(expanded.catalogIndexTableNames()).doesNotContain("customers");
        assertThat(expanded.selectedTableNames()).doesNotContain("imaginary_table");
    }

    @Test
    void deniedColumnId_inDenseHits_isDropped() {
        String deniedColId = SchemaFragmentFactory.buildId("test_catalog", SchemaFragmentKind.COLUMN, "customers",
                "secret_hash", "-");

        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model, "Lookup secret", "",
                List.of(), List.of(new ScoredFragment(deniedColId, 0.99)), catalog, SelectionMode.LINKED,
                PlannerOptions.DEFAULT);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);

        assertThat(selection.denseColumns()).doesNotContain("customers.secret_hash");
        if (selection.selectedColumnsByTable().containsKey("customers")) {
            assertThat(selection.selectedColumnsByTable().get("customers")).doesNotContain("secret_hash");
        }
    }

    @Test
    void catalogIndex_containsUnselectedTableName_andNotDeniedColumn() {
        PlannerOptions options = new PlannerOptions(1, 0, 10, 2, 2, 2, 2, 0, true, 40, 12, 16000);

        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model, "Show orders", "",
                List.of(), List.of(), catalog, SelectionMode.LINKED, options);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);

        assertThat(selection.catalogIndexTableNames()).contains("customers", "suppliers", "audit_logs");
        assertThat(selection.catalogIndexTableNames()).doesNotContain("secret_hash");
    }

    @Test
    void compactMode_tablesNamedByBusinessTerm_getNonPkColumns() {
        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model, "What is the revenue?", "",
                List.of(), List.of(), catalog, SelectionMode.COMPACT, PlannerOptions.DEFAULT);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);

        assertThat(selection.selectedTableNames()).contains("orders");
        assertThat(selection.selectedColumns("orders")).contains("id", "customer_id", "status");
    }

    @Test
    void compactMode_exactVerifiedQuestion_pullsSqlTablesAndQuestion() {
        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model, "Top customers in Cairo",
                "", List.of(), List.of(), catalog, SelectionMode.COMPACT, PlannerOptions.DEFAULT);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);

        assertThat(selection.selectedVerifiedQuestions()).contains("Top customers in Cairo");
        assertThat(selection.selectedTableNames()).contains("customers");
        assertThat(selection.keywordOrVerifiedPullTables()).contains("customers");
    }

    @Test
    void bridgeRankingPrefersBridgeConnectingTwoSelectedTables() {
        // When orders and products are selected (maxTables=2), order_items connects BOTH selected tables
        // (countConnectedSelected=2) whereas customers and categories only connect 1 selected table.
        PlannerOptions options = new PlannerOptions(2, 1, 10, 2, 2, 1, 2, 1, true, 2, 12, 16000);

        String vq2Id = SchemaFragmentFactory.buildId("test_catalog", SchemaFragmentKind.VERIFIED_QUERY, "-", "-",
                SchemaFragmentFactory.sha256Hex16("Orders by status"));
        String vq3Id = SchemaFragmentFactory.buildId("test_catalog", SchemaFragmentKind.VERIFIED_QUERY, "-", "-",
                SchemaFragmentFactory.sha256Hex16("Supplier products"));

        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(model,
                "Show orders and products revenue", "", List.of(),
                List.of(new ScoredFragment(vq2Id, 0.8), new ScoredFragment(vq3Id, 0.7)), catalog, SelectionMode.LINKED,
                options);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);

        assertThat(selection.selectedTableNames()).contains("orders", "products");
        assertThat(selection.structuralBridgeTables()).containsExactly("order_items");
        assertThat(selection.selectedTerms()).contains("revenue");
        assertThat(selection.selectedVerifiedQuestions()).contains("Orders by status")
                .doesNotContain("Supplier products");
        // 3 expanded tables (orders, products, order_items), 4 unexpanded; catalogIndexMaxTables = 2 -> 2 + 2 remaining
        assertThat(selection.catalogIndexTableNames()).hasSize(2);
        assertThat(selection.catalogIndexRemainingCount()).isEqualTo(2);
    }

    @Test
    void expandSupportsQualifiedColumnsAndSkipsDeniedColumnsAndIsNoopInFullMode() {
        PlannerOptions options = new PlannerOptions(2, 1, 10, 2, 2, 1, 2, 1, true, 2, 12, 16000);
        SchemaPromptSelection base = SchemaSelectionPlanner.plan(new SchemaSelectionPlanner.PlanInput(model,
                "Show orders and products revenue", "", List.of(), List.of(), catalog, SelectionMode.LINKED, options));

        SchemaPromptSelection expanded = SchemaSelectionPlanner.expand(base,
                Set.of("customers.city", "customers.secret_hash", "orders.status", "   "), model, options);
        assertThat(expanded.selectedTableNames()).contains("customers");
        assertThat(expanded.selectedColumns("customers")).contains("city", "id").doesNotContain("secret_hash");

        SchemaPromptSelection full = SchemaPromptSelection.full(model);
        assertThat(SchemaSelectionPlanner.expand(full, Set.of("customers.city"), model, options)).isSameAs(full);
    }

    @Test
    void buildPlanHintAndSummaryReflectModeAndSelectedEntities() {
        PlannerOptions options = new PlannerOptions(2, 1, 10, 2, 2, 1, 2, 1, true, 2, 12, 16000);
        SchemaPromptSelection linked = SchemaSelectionPlanner.plan(new SchemaSelectionPlanner.PlanInput(model,
                "Show orders revenue", "", List.of(), List.of(), catalog, SelectionMode.LINKED, options));

        String hint = SchemaSelectionPlanner.buildPlanHint(model, linked.selectedTableNames(), linked.selectedTerms());
        assertThat(hint).contains("Relevant table: `orders`").contains("Applicable business term: **revenue**");

        String linkedSummary = SchemaSelectionPlanner.buildSummary(linked);
        assertThat(linkedSummary).contains("mode=LINKED").doesNotContain("degraded=true");
    }

    @Test
    void compactModeRestrictsBridgeTableToPrimaryKeyColumns() {
        PlannerOptions options = new PlannerOptions(2, 1, 10, 2, 2, 1, 2, 1, true, 2, 12, 16000);
        SchemaPromptSelection compactSelection = SchemaSelectionPlanner.plan(new SchemaSelectionPlanner.PlanInput(model,
                "Show orders", "", List.of(), List.of(), catalog, SelectionMode.COMPACT, options));

        assertThat(SchemaSelectionPlanner.buildSummary(compactSelection)).contains("mode=COMPACT degraded=true");
        assertThat(compactSelection.selectedColumns("customers")).containsExactly("id");
    }
}
