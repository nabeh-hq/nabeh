package io.github.nabehhq.nabeh.web;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;

import static org.assertj.core.api.Assertions.assertThat;

class SanitizedSchemaFactoryTest {

    @Test
    void build_omitsDeniedColumns() {
        SemanticTable table = new SemanticTable("customers", "Customer accounts", List.of(), List.of("password_hash"),
                List.of(new SemanticColumn("id", "integer", true, "Primary key", null, null, null), new SemanticColumn(
                        "password_hash", "varchar", false, "Secret hash", null, List.of("abc"), null)),
                List.of());
        SemanticModel model = new SemanticModel(1, "demo", "H2", List.of(table),
                List.of(new SemanticVerifiedQuery("Show all customers", "SELECT id FROM customers")),
                List.of(new SemanticBusinessTerm("vip", List.of(), "High-value customers")),
                new SemanticSettings(100, 1000));

        SanitizedSchemaResponse response = new SanitizedSchemaFactory().build(model);

        assertThat(response.tables()).hasSize(1);
        assertThat(response.tables().get(0).columns()).extracting(SemanticColumn::name).containsExactly("id");
        assertThat(response.verifiedQueries()).hasSize(1);
        assertThat(response.businessTerms()).extracting(SemanticBusinessTerm::term).containsExactly("vip");
    }

    @Test
    void schemaVersionIsStableAndChangesWithTheSanitizedModel() {
        SemanticTable table = new SemanticTable("customers", "Customer accounts", List.of(), List.of(),
                List.of(new SemanticColumn("id", "integer", true, "Primary key", null, null, null)), List.of());
        SemanticModel model = new SemanticModel(1, "demo", "H2", List.of(table), List.of(), List.of(),
                new SemanticSettings(100, 1000));
        SanitizedSchemaFactory factory = new SanitizedSchemaFactory();

        String first = factory.build(model).schemaVersion();
        String second = factory.build(model).schemaVersion();
        SemanticTable changedTable = new SemanticTable("customers", "Customer accounts", List.of("clients"), List.of(),
                table.columns(), List.of());
        SemanticModel changed = new SemanticModel(1, "demo", "H2", List.of(changedTable), List.of(), List.of(),
                new SemanticSettings(100, 1000));

        assertThat(first).isNotBlank().isEqualTo(second);
        assertThat(factory.build(changed).schemaVersion()).isNotEqualTo(first);
    }
}
