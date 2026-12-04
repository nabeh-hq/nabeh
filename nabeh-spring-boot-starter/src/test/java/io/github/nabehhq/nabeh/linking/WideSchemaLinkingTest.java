package io.github.nabehhq.nabeh.linking;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.linking.PlannerOptions;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaFragment;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaFragmentFactory;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaFragmentKind;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaPromptSelection;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaSelectionPlanner;
import io.github.nabehhq.nabeh.core.semantic.linking.ScoredFragment;
import io.github.nabehhq.nabeh.core.semantic.linking.SelectionMode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 40-table wide-schema plumbing fixture test asserting NFR6 and §11.3 gates: - ≥ 50% prompt character reduction vs full
 * render - Planted table's documented non-denied columns are present (recall-biased column fill D13) - Distractor
 * columns and samples are absent - Distractor table names may appear in the catalog index - Denied columns never appear
 * in rendered prompts (G4)
 */
class WideSchemaLinkingTest {

    private SemanticModel wideModel;
    private SchemaPromptRenderer renderer;
    private Map<String, SchemaFragment> catalog;

    @BeforeEach
    void setUp() {
        renderer = new SchemaPromptRenderer();
        List<SemanticTable> tables = new ArrayList<>();

        // 1. Planted target table: invoices
        List<SemanticColumn> invoiceCols = List.of(
                new SemanticColumn("id", "bigint", true, "Primary key of invoice", null, null, null),
                new SemanticColumn("customer_id", "bigint", false, "Reference to customer", null, null, null),
                new SemanticColumn("invoice_number", "varchar", false, "Unique invoice reference code", null,
                        List.of("INV-2026-001", "INV-2026-002"), null),
                new SemanticColumn("invoice_date", "date", false, "Billing date", null, null, null),
                new SemanticColumn("amount", "decimal", false, "Total billed amount", null, null, null),
                new SemanticColumn("tax_amount", "decimal", false, "Applicable sales tax", null, null, null),
                new SemanticColumn("status", "varchar", false, "Invoice payment status",
                        List.of("DRAFT", "PAID", "VOID"), null, null),
                new SemanticColumn("notes", "text", false, "Customer billing notes", null, null, null),
                new SemanticColumn("card_number", "varchar", false, "Card PAN for payment processing", null, null,
                        null));

        SemanticTable invoicesTable = new SemanticTable("invoices", "Customer billing invoices and receipts",
                List.of("bills", "receipts", "فواتير"), List.of("card_number"), // Denied column (G4)
                invoiceCols, List.of());
        tables.add(invoicesTable);

        // 2. 39 Distractor tables: distractor_01 to distractor_39
        for (int i = 1; i <= 39; i++) {
            String tableName = String.format("distractor_%02d", i);
            List<SemanticColumn> distractorCols = List.of(
                    new SemanticColumn("id", "bigint", true, "Primary key of " + tableName, null, null, null),
                    new SemanticColumn("code", "varchar", false, "Internal code for " + tableName, null,
                            List.of("CODE_A", "CODE_B"), null),
                    new SemanticColumn("label", "varchar", false, "Display label for " + tableName, null, null, null),
                    new SemanticColumn("category", "varchar", false, "Categorization",
                            List.of("CAT_1", "CAT_2", "CAT_3"), null, null),
                    new SemanticColumn("description", "text", false, "Detailed notes for " + tableName, null, null,
                            null));

            tables.add(new SemanticTable(tableName, "Auxiliary entity " + tableName + " for background domain tracking",
                    List.of("aux_" + i), List.of(), distractorCols, List.of()));
        }

        wideModel = new SemanticModel(1, "wide_catalog", "postgres", tables, List.of(), List.of(),
                new SemanticSettings(50, 1000));

        List<SchemaFragment> fragments = SchemaFragmentFactory.createFragments(wideModel);
        catalog = fragments.stream().collect(Collectors.toMap(SchemaFragment::id, f -> f));
    }

    @Test
    void wideSchema_linkedRenderAchievesOver50PercentReduction_andSatisfiesSecurityAndQualityConstraints() {
        // Full render baseline
        String fullPrompt = renderer.render(wideModel);

        // Planted dense hits for invoices
        String invoiceTableFragId = SchemaFragmentFactory.buildId("wide_catalog", SchemaFragmentKind.TABLE, "invoices",
                "-", "-");
        String invoiceNumberFragId = SchemaFragmentFactory.buildId("wide_catalog", SchemaFragmentKind.COLUMN,
                "invoices", "invoice_number", "-");

        List<ScoredFragment> denseHits = List.of(new ScoredFragment(invoiceTableFragId, 0.95),
                new ScoredFragment(invoiceNumberFragId, 0.90));

        PlannerOptions options = new PlannerOptions(8, 4, 16, 4, 2, 2, 4, 1, true, 40, 12, 16000);

        SchemaSelectionPlanner.PlanInput input = new SchemaSelectionPlanner.PlanInput(wideModel,
                "Show invoice INV-2026-001 amount", "", List.of(), denseHits, catalog, SelectionMode.LINKED, options);

        SchemaPromptSelection selection = SchemaSelectionPlanner.plan(input);
        String linkedPrompt = renderer.render(wideModel, selection);

        // 1. Planted table invoices is selected
        assertThat(selection.selectedTableNames()).contains("invoices");

        // 2. All non-denied documented columns of invoices are present (D13 recall-biased fill)
        assertThat(linkedPrompt).contains("### Table: `invoices`").contains("Customer billing invoices and receipts")
                .contains("`id` (bigint) [PK]").contains("`customer_id` (bigint)")
                .contains("`invoice_number` (varchar)").contains("`invoice_date` (date)").contains("`amount` (decimal)")
                .contains("`tax_amount` (decimal)").contains("`status` (varchar").contains("`notes` (text)");

        // 3. Denied column card_number must NEVER appear in the rendered prompt (G4)
        assertThat(linkedPrompt).doesNotContain("card_number");

        // 4. Distractor columns and samples are absent from the prompt
        String distractorSample = "CODE_A";
        assertThat(linkedPrompt).doesNotContain("distractor_15.code");
        assertThat(linkedPrompt).doesNotContain(distractorSample);
        assertThat(linkedPrompt).doesNotContain("### Table: `distractor_15`");

        // 5. Distractor table name may appear under the catalog index heading (D10, FR17)
        assertThat(linkedPrompt).contains("### 4b. OTHER TABLES");
        assertThat(linkedPrompt).contains("`distractor_15`");

        // 6. Character reduction ≥ 50% vs full render (NFR6)
        double reduction = 1.0 - ((double) linkedPrompt.length() / fullPrompt.length());
        System.out.printf("Wide schema full prompt chars: %d, linked prompt chars: %d, reduction: %.1f%%%n",
                fullPrompt.length(), linkedPrompt.length(), reduction * 100.0);

        assertThat(linkedPrompt.length()).isLessThanOrEqualTo((int) (fullPrompt.length() * 0.50));
        assertThat(reduction).isGreaterThanOrEqualTo(0.50);
    }
}
