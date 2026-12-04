package io.github.nabehhq.nabeh.core.semantic;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.SemanticLayerException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SemanticModelLoaderTest {

    private SemanticModelLoader loader;

    private static final String VALID_YAML = """
            nabeh-semantic-layer-version: 1
            catalog: nabeh_retail
            dialect: h2
            tables:
              - name: orders
                description: "Customer orders placed in the online store"
                synonyms: ["purchases", "sales", "طلبات", "مبيعات"]
                denyColumns: ["internal_audit_token"]
                columns:
                  - name: order_id
                    type: integer
                    pk: true
                    description: "Unique order identifier"
                  - name: status
                    type: varchar
                    enum: [NEW, PAID, SHIPPED, CANCELLED]
                    description: "Lifecycle status"
                  - name: shipping_city
                    type: varchar
                    samples: ["Cairo", "Alexandria", "Giza"]
                    description: "Destination city name"
                  - name: total_amount
                    type: decimal
                    unit: EGP
                    description: "Order total in EGP"
                  - name: internal_audit_token
                    type: varchar
                    description: "Secret token"
                joins:
                  - to: order_items
                    type: one-to-many
                    on: "orders.order_id = order_items.order_id"
              - name: order_items
                description: "Line items in each order"
                columns:
                  - name: item_id
                    type: integer
                    pk: true
                  - name: order_id
                    type: integer
                  - name: price
                    type: decimal
            verifiedQueries:
              - question: "Total revenue in October 2026"
                sql: "SELECT SUM(total_amount) FROM orders WHERE status = 'PAID'"
            businessTerms:
              - term: "revenue"
                synonyms: ["إيرادات"]
                definition: "SUM(orders.total_amount) where status = 'PAID'"
            settings:
              defaultLimit: 50
              maxLimit: 500
            """;

    @BeforeEach
    void setUp() {
        loader = new SemanticModelLoader();
    }

    @Test
    void loadValidYaml() {
        SemanticModel model = loader.load(VALID_YAML);

        assertThat(model.version()).isEqualTo(1);
        assertThat(model.catalog()).isEqualTo("nabeh_retail");
        assertThat(model.dialect()).isEqualTo("h2");
        assertThat(model.tables()).hasSize(2);
        assertThat(model.isTableAllowed("orders")).isTrue();
        assertThat(model.isTableAllowed("ORDERS")).isTrue();
        assertThat(model.isTableAllowed("non_existent")).isFalse();

        SemanticTable orders = model.findTable("orders").orElseThrow();
        assertThat(orders.isColumnDenied("internal_audit_token")).isTrue();
        assertThat(orders.isColumnDenied("INTERNAL_AUDIT_TOKEN")).isTrue();
        assertThat(orders.isColumnDenied("order_id")).isFalse();

        assertThat(model.verifiedQueries()).hasSize(1);
        assertThat(model.businessTerms()).hasSize(1);
        assertThat(model.settings().defaultLimit()).isEqualTo(50);
        assertThat(model.settings().maxLimit()).isEqualTo(500);
    }

    @Test
    void rejectUnsupportedVersion() {
        String yaml = VALID_YAML.replace("nabeh-semantic-layer-version: 1", "nabeh-semantic-layer-version: 2");
        assertThatThrownBy(() -> loader.load(yaml)).isInstanceOf(SemanticLayerException.class)
                .hasMessageContaining("Unsupported semantic layer version: 2");
    }

    @Test
    void rejectMissingCatalog() {
        String yaml = VALID_YAML.replace("catalog: nabeh_retail", "catalog: \"\"");
        assertThatThrownBy(() -> loader.load(yaml)).isInstanceOf(SemanticLayerException.class)
                .hasMessageContaining("catalog");
    }

    @Test
    void rejectDuplicateTable() {
        String yaml = """
                nabeh-semantic-layer-version: 1
                catalog: demo
                dialect: postgres
                tables:
                  - name: customers
                    columns:
                      - name: id
                        type: int
                  - name: CUSTOMERS
                    columns:
                      - name: id
                        type: int
                """;
        assertThatThrownBy(() -> loader.load(yaml)).isInstanceOf(SemanticLayerException.class)
                .hasMessageContaining("Duplicate table");
    }

    @Test
    void rejectUnknownJoinTarget() {
        String yaml = """
                nabeh-semantic-layer-version: 1
                catalog: demo
                dialect: postgres
                tables:
                  - name: orders
                    columns:
                      - name: id
                        type: int
                    joins:
                      - to: unknown_table
                        type: one-to-many
                        on: "orders.id = unknown_table.order_id"
                """;
        assertThatThrownBy(() -> loader.load(yaml)).isInstanceOf(SemanticLayerException.class)
                .hasMessageContaining("undeclared table 'unknown_table'");
    }

    @Test
    void rejectEmptyJoinCondition() {
        String yaml = """
                nabeh-semantic-layer-version: 1
                catalog: demo
                dialect: postgres
                tables:
                  - name: orders
                    columns:
                      - name: id
                        type: int
                    joins:
                      - to: items
                        type: one-to-many
                        on: "   "
                  - name: items
                    columns:
                      - name: id
                        type: int
                """;
        assertThatThrownBy(() -> loader.load(yaml)).isInstanceOf(SemanticLayerException.class)
                .hasMessageContaining("empty 'on' expression");
    }

    @Test
    void promptRendererOmitsDeniedColumnsAndIncludesRules() {
        SemanticModel model = loader.load(VALID_YAML);
        Clock fixedClock = Clock.fixed(Instant.parse("2026-10-18T10:00:00Z"), ZoneId.of("UTC"));
        SchemaPromptRenderer renderer = new SchemaPromptRenderer(fixedClock);

        String prompt = renderer.render(model);

        assertThat(prompt).contains("Target SQL Dialect: `H2`").contains("English Data Storage")
                .contains("Entity Literal Translation").contains("orders").contains("order_id")
                .contains("shipping_city").contains("Cairo").doesNotContain("internal_audit_token") // Denied column
                                                                                                    // omitted!
                .contains("Total revenue in October 2026").contains("revenue");

        String temporalContext = renderer.renderTemporalContext("UTC");
        assertThat(temporalContext).contains("2026-10-18 10:00:00 UTC");
    }
}
