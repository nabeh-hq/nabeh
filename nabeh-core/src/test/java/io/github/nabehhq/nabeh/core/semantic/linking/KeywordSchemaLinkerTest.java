package io.github.nabehhq.nabeh.core.semantic.linking;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;

import static org.assertj.core.api.Assertions.assertThat;

class KeywordSchemaLinkerTest {

    private SemanticModel retailModel;
    private KeywordSchemaLinker linker;

    @BeforeEach
    void setUp() {
        SemanticTable orders = new SemanticTable("orders", "Store orders", List.of("sales", "purchases", "مبيعات"),
                List.of(), List.of(new SemanticColumn("id", "integer", true, "Order ID", null, null, null)), List.of());

        SemanticTable customers = new SemanticTable("customers", "Customer profiles", List.of("clients", "عملاء"),
                List.of(), List.of(new SemanticColumn("id", "integer", true, "Customer ID", null, null, null)),
                List.of());

        SemanticBusinessTerm revenue = new SemanticBusinessTerm("revenue", List.of("sales_revenue", "إيرادات"),
                "Gross sales value from completed orders calculated as SUM(total_amount)");

        retailModel = new SemanticModel(1, "retail_demo", "h2", List.of(orders, customers), List.of(), List.of(revenue),
                new SemanticSettings(50, 500));

        linker = new KeywordSchemaLinker();
    }

    @Test
    void link_withTableSynonym_matchesExpectedPlanHint() {
        SchemaLinkRequest request = new SchemaLinkRequest("Show me top sales", "", List.of(), retailModel,
                SchemaLinkMode.ALWAYS);

        SchemaLinkResult result = linker.link(request);

        assertThat(result.planHint()).contains("- Relevant table: `orders` (Store orders)");
        assertThat(result.selection().selectedTableNames()).contains("orders");
        assertThat(result.selection().mode()).isEqualTo(SelectionMode.LINKED);
    }

    @Test
    void link_withArabicSynonym_matchesExpectedPlanHint() {
        SchemaLinkRequest request = new SchemaLinkRequest("ما هي الإيرادات الإجمالية؟", "", List.of(), retailModel,
                SchemaLinkMode.ALWAYS);

        SchemaLinkResult result = linker.link(request);

        assertThat(result.planHint()).contains(
                "- Applicable business term: **revenue**: Gross sales value from completed orders calculated as SUM(total_amount)");
        assertThat(result.selection().selectedTerms()).contains("revenue");
    }

    @Test
    void link_withNoMatch_producesEmptyPlanHint() {
        SchemaLinkRequest request = new SchemaLinkRequest("What is the weather today?", "", List.of(), retailModel,
                SchemaLinkMode.ALWAYS);

        SchemaLinkResult result = linker.link(request);

        assertThat(result.planHint()).isEmpty();
    }

    @Test
    void link_inAutoModeUnderTableThreshold_usesFullRender() {
        SchemaLinkRequest request = new SchemaLinkRequest("Show me recent sales", "", List.of(), retailModel,
                SchemaLinkMode.AUTO);

        SchemaLinkResult result = linker.link(request);

        // Retail model has 2 tables <= 12 threshold -> FULL render
        assertThat(result.selection().mode()).isEqualTo(SelectionMode.FULL);
        assertThat(result.selection().selectedTableNames()).contains("orders", "customers");
    }

    @Test
    void link_inNeverMode_alwaysUsesFullRender() {
        SchemaLinkRequest request = new SchemaLinkRequest("Show me recent sales", "", List.of(), retailModel,
                SchemaLinkMode.NEVER);

        SchemaLinkResult result = linker.link(request);

        assertThat(result.selection().mode()).isEqualTo(SelectionMode.FULL);
        assertThat(result.selection().selectedTableNames()).contains("orders", "customers");
    }
}
