package io.github.nabehhq.nabeh.core.semantic.linking;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticJoin;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SchemaFragmentFactoryTest {

    @Test
    void nullInputs_throwNpe() {
        assertThatThrownBy(() -> SchemaFragmentFactory.createFragments(null)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("model");

        SemanticModel model = createTestModel();
        assertThatThrownBy(() -> SchemaFragmentFactory.createFragments(model, null))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("options");
    }

    @Test
    void factory_omitsDeniedColumnsFromFragmentsAndTableColumnsLine() {
        SemanticModel model = createTestModel();
        List<SchemaFragment> fragments = SchemaFragmentFactory.createFragments(model);

        // Denied column is secret_hash
        assertThat(fragments).noneMatch(f -> f.embeddingText().contains("secret_hash"))
                .noneMatch(f -> "secret_hash".equals(f.columnName()));

        SchemaFragment tableFragment = fragments.stream()
                .filter(f -> f.kind() == SchemaFragmentKind.TABLE && "orders".equals(f.tableName())).findFirst()
                .orElseThrow();

        assertThat(tableFragment.embeddingText()).contains("columns: id, status, city").doesNotContain("secret_hash");
    }

    @Test
    void factory_producesStableDeterministicIds() {
        SemanticModel model = createTestModel();
        List<SchemaFragment> run1 = SchemaFragmentFactory.createFragments(model);
        List<SchemaFragment> run2 = SchemaFragmentFactory.createFragments(model);

        assertThat(run1).hasSameSizeAs(run2);
        for (int i = 0; i < run1.size(); i++) {
            assertThat(run1.get(i).id()).isEqualTo(run2.get(i).id());
            assertThat(run1.get(i).embeddingText()).isEqualTo(run2.get(i).embeddingText());
        }

        // Check specific ID format
        SchemaFragment orderIdCol = run1.stream().filter(f -> "id".equals(f.columnName())).findFirst().orElseThrow();
        assertThat(orderIdCol.id()).isEqualTo("nabeh-schema:retail_test:COLUMN:orders:id:-");

        SchemaFragment termFrag = run1.stream().filter(f -> f.kind() == SchemaFragmentKind.BUSINESS_TERM).findFirst()
                .orElseThrow();
        assertThat(termFrag.id()).startsWith("nabeh-schema:retail_test:BUSINESS_TERM:-:-:");
    }

    @Test
    void factory_omitsSamplesWhenOptionIsFalse() {
        SemanticModel model = createTestModel();

        List<SchemaFragment> withSamples = SchemaFragmentFactory.createFragments(model, new SchemaIndexOptions(true));
        List<SchemaFragment> withoutSamples = SchemaFragmentFactory.createFragments(model,
                new SchemaIndexOptions(false));

        SchemaFragment cityWith = withSamples.stream().filter(f -> "city".equals(f.columnName())).findFirst()
                .orElseThrow();
        assertThat(cityWith.embeddingText()).contains("samples: Cairo, Alexandria");

        SchemaFragment cityWithout = withoutSamples.stream().filter(f -> "city".equals(f.columnName())).findFirst()
                .orElseThrow();
        assertThat(cityWithout.embeddingText()).doesNotContain("samples:");
    }

    @Test
    void factory_verifiedQueryEmbeddingTextContainsQuestionAndNoSqlKeywordsFromBody() {
        SemanticModel model = createTestModel();
        List<SchemaFragment> fragments = SchemaFragmentFactory.createFragments(model);

        SchemaFragment vqFrag = fragments.stream().filter(f -> f.kind() == SchemaFragmentKind.VERIFIED_QUERY)
                .findFirst().orElseThrow();

        assertThat(vqFrag.embeddingText()).isEqualTo("verified question: How much paid in Cairo?")
                .doesNotContain("SELECT").doesNotContain("SUM").doesNotContain("FROM orders");
    }

    private SemanticModel createTestModel() {
        SemanticColumn pkCol = new SemanticColumn("id", "integer", true, "Order ID", null, null, null);
        SemanticColumn statusCol = new SemanticColumn("status", "varchar", false, "Status", List.of("NEW", "PAID"),
                null, null);
        SemanticColumn cityCol = new SemanticColumn("city", "varchar", false, "Destination", null,
                List.of("Cairo", "Alexandria"), null);
        SemanticColumn secretCol = new SemanticColumn("secret_hash", "varchar", false, "Secret password", null, null,
                null);

        SemanticJoin join = new SemanticJoin("order_items", "one-to-many", "orders.id = order_items.order_id");

        SemanticTable table = new SemanticTable("orders", "Store orders", List.of("sales"), List.of("secret_hash"),
                List.of(pkCol, statusCol, cityCol, secretCol), List.of(join));

        SemanticBusinessTerm term = new SemanticBusinessTerm("revenue", List.of("sales_revenue"),
                "SUM(orders.amount) for PAID orders");

        SemanticVerifiedQuery vq = new SemanticVerifiedQuery("How much paid in Cairo?",
                "SELECT SUM(amount) FROM orders WHERE status = 'PAID' AND city = 'Cairo'");

        return new SemanticModel(1, "retail_test", "postgres", List.of(table), List.of(vq), List.of(term),
                new SemanticSettings(25, 250));
    }
}
