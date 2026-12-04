package io.github.nabehhq.nabeh.core.continuation;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;

import static org.assertj.core.api.Assertions.assertThat;

class SqlOrderStabilizerTest {

    @Test
    void appendsPrimaryKeyTieBreakerToOrderedSingleTableSelect() {
        SemanticModel model = model("postgresql",
                List.of(new SemanticColumn("id", "integer", true, "ID", null, null, null),
                        new SemanticColumn("created_at", "timestamp", false, "Created", null, null, null)),
                List.of());

        SqlOrderStabilizer.StabilizationResult result = SqlOrderStabilizer
                .stabilize("SELECT id, created_at FROM orders ORDER BY created_at DESC LIMIT 100", model);

        assertThat(result.stabilized()).isTrue();
        assertThat(result.orderDeterministic()).isTrue();
        assertThat(result.sql()).contains("orders.id");
    }

    @Test
    void injectsPrimaryKeyOrderWhenUnorderedSingleTableSelect() {
        SemanticModel model = model("mysql", List.of(new SemanticColumn("id", "integer", true, "ID", null, null, null),
                new SemanticColumn("key", "string", true, "Reserved Key", null, null, null)), List.of());

        SqlOrderStabilizer.StabilizationResult result = SqlOrderStabilizer.stabilize("SELECT id FROM orders LIMIT 50",
                model);

        assertThat(result.stabilized()).isTrue();
        assertThat(result.orderDeterministic()).isTrue();
        assertThat(result.sql()).containsIgnoringCase("ORDER BY");
        assertThat(result.sql()).contains("orders.id").contains("orders.`key`");
    }

    @Test
    void skipsWhenAllPrimaryKeysAlreadyPresentInOrderBy() {
        SemanticModel model = model("postgresql",
                List.of(new SemanticColumn("id", "integer", true, "ID", null, null, null)), List.of());

        SqlOrderStabilizer.StabilizationResult result = SqlOrderStabilizer
                .stabilize("SELECT id FROM orders ORDER BY id ASC", model);

        assertThat(result.stabilized()).isFalse();
        assertThat(result.orderDeterministic()).isTrue();
    }

    @Test
    void leavesDistinctGroupByJoinsAndUnionsUntouched() {
        SemanticModel model = model("postgresql",
                List.of(new SemanticColumn("id", "integer", true, "ID", null, null, null),
                        new SemanticColumn("customer_id", "integer", false, "CID", null, null, null)),
                List.of());

        assertThat(SqlOrderStabilizer.stabilize("SELECT DISTINCT customer_id FROM orders", model).stabilized())
                .isFalse();
        assertThat(SqlOrderStabilizer.stabilize("SELECT customer_id, COUNT(*) FROM orders GROUP BY customer_id", model)
                .stabilized()).isFalse();
        assertThat(SqlOrderStabilizer.stabilize("SELECT o.id FROM orders o JOIN orders p ON o.id = p.id", model)
                .stabilized()).isFalse();
        assertThat(
                SqlOrderStabilizer.stabilize("SELECT id FROM orders UNION SELECT id FROM orders", model).stabilized())
                        .isFalse();
    }

    @Test
    void skipsDeniedPrimaryKeyColumn() {
        SemanticModel model = model("postgresql",
                List.of(new SemanticColumn("secret_pk", "integer", true, "PK", null, null, null)),
                List.of("secret_pk"));

        SqlOrderStabilizer.StabilizationResult result = SqlOrderStabilizer.stabilize("SELECT 1 FROM orders", model);

        assertThat(result.stabilized()).isFalse();
        assertThat(result.orderDeterministic()).isFalse();
    }

    private static SemanticModel model(String dialect, List<SemanticColumn> cols, List<String> denied) {
        SemanticTable table = new SemanticTable("orders", "Orders", List.of(), denied, cols, List.of());
        return new SemanticModel(1, "shop", dialect, List.of(table), List.of(), List.of(),
                new SemanticSettings(50, 500));
    }
}
