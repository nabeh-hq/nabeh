package io.github.nabehhq.nabeh.demo;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import io.github.nabehhq.nabeh.api.AskRequest;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehService;
import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.autoconfigure.NabehChatModel;
import io.github.nabehhq.nabeh.linking.SchemaIndexCoordinator;
import io.github.nabehhq.nabeh.linking.SchemaLinkingStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = { DemoApplication.class, DemoApplicationTest.MockAiConfig.class })
@ActiveProfiles("test")
@Testcontainers
class DemoApplicationTest {

    private static final String REVENUE_SQL = """
            SELECT SUM(o.total_amount) AS total_revenue
            FROM orders o
            JOIN customers c ON o.customer_id = c.customer_id
            WHERE c.city = 'Cairo' AND o.status = 'COMPLETED'
            """;

    /** SUM(total_amount) for COMPLETED Cairo orders in the deterministic retail_demo seed. */
    private static final String CAIRO_COMPLETED_REVENUE = "1215.00";

    @Container
    static final MySQLContainer mysql = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
            .withDatabaseName("retail_demo").withUsername("root").withPassword("root")
            .withInitScript("db/init/mysql-init.sql");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "nabeh_migrator");
        registry.add("spring.datasource.password", () -> "nabeh_migrator");
        // The Nabeh starter publishes a read-only pool, so the migration needs its own connection.
        registry.add("spring.liquibase.url", mysql::getJdbcUrl);
        registry.add("spring.liquibase.user", () -> "nabeh_migrator");
        registry.add("spring.liquibase.password", () -> "nabeh_migrator");
        registry.add("nabeh.datasource.url", mysql::getJdbcUrl);
        registry.add("nabeh.datasource.username", () -> "nabeh_reader");
        registry.add("nabeh.datasource.password", () -> "nabeh_reader");
    }

    @Autowired
    private NabehService nabehService;

    @Autowired
    private SchemaIndexCoordinator schemaIndexCoordinator;

    @BeforeEach
    void waitForSchemaIndex() throws InterruptedException {
        MockAiConfig.prompts.clear();
        for (int i = 0; i < 100; i++) {
            if (schemaIndexCoordinator.getStatus() == SchemaLinkingStatus.UP) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Schema index did not publish: " + schemaIndexCoordinator.getStatus());
    }

    @Test
    void contextLoadsAndPipelineExecutesAgainstRetailDb() {
        AskRequest request = new AskRequest("What is total revenue in Cairo?");
        QueryResult result = nabehService.ask(request);

        assertThat(result.sql()).containsIgnoringCase("SELECT");
        assertThat(result.sql()).containsIgnoringCase("orders");
        assertThat(result.sql()).containsIgnoringCase("customers");
        assertThat(result.rowCount()).isGreaterThan(0);
        BigDecimal revenue = decimalColumn(result.rows().get(0), "total_revenue");
        assertThat(revenue).isEqualByComparingTo(CAIRO_COMPLETED_REVENUE);
        assertLinkedPromptOmitsDistractorColumns();
    }

    @Test
    void arabicQuestionExecutesSuccessfully() {
        AskRequest request = new AskRequest("ما هو إجمالي الإيرادات في مدينة القاهرة؟");
        QueryResult result = nabehService.ask(request);

        assertThat(result.rowCount()).isGreaterThan(0);
        assertThat(result.language()).isEqualTo("ar");
        assertThat(result.answer()).contains(CAIRO_COMPLETED_REVENUE).matches(".*[\\u0600-\\u06FF].*");
        assertThat(decimalColumn(result.rows().get(0), "total_revenue")).isEqualByComparingTo(CAIRO_COMPLETED_REVENUE);
    }

    @Test
    void denyColumnsBlocksAccessToPasswordHash() {
        AskRequest request = new AskRequest("Show app user password hashes");
        assertThatThrownBy(() -> nabehService.ask(request)).isInstanceOf(GuardRejectedException.class)
                .hasMessageContaining("password_hash");
    }

    @Test
    void denyColumnsBlocksStarProjection() {
        AskRequest request = new AskRequest("Give me star app users");
        assertThatThrownBy(() -> nabehService.ask(request)).isInstanceOf(GuardRejectedException.class)
                .hasMessageContaining("STAR_SELECT_DENIED");
    }

    @Test
    void readerCannotInsert() {
        assertThatThrownBy(() -> {
            try (Connection conn = DriverManager.getConnection(mysql.getJdbcUrl(), "nabeh_reader", "nabeh_reader");
                    Statement stmt = conn.createStatement()) {
                stmt.execute("INSERT INTO customers (customer_id, full_name, email, city, account_status, signup_date) "
                        + "VALUES (99, 'Nowhere', 'nowhere@example.com', 'Cairo', 'ACTIVE', '2026-01-01')");
            }
        }).isInstanceOf(SQLException.class);
    }

    private static void assertLinkedPromptOmitsDistractorColumns() {
        String prompt = String.join("\n", MockAiConfig.prompts);
        assertThat(prompt).contains("orders");
        assertThat(prompt).contains("OTHER TABLES");
        assertThat(prompt).contains("app_users");
        assertThat(prompt).doesNotContain("role_name");
        assertThat(prompt).doesNotContain("password_hash");
    }

    private static BigDecimal decimalColumn(Map<String, Object> row, String name) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return (BigDecimal) entry.getValue();
            }
        }
        throw new AssertionError("Missing column " + name + " in " + row.keySet());
    }

    @TestConfiguration
    static class MockAiConfig {

        static final List<String> prompts = new CopyOnWriteArrayList<>();

        @Bean
        @Primary
        @NabehChatModel
        ChatModel mockChatModel() {
            return prompt -> {
                String userText = prompt.getInstructions().get(prompt.getInstructions().size() - 1).getText();
                prompts.add(prompt.getInstructions().stream()
                        .map(message -> message.getText() == null ? "" : message.getText())
                        .reduce("", (left, right) -> left + "\n" + right));

                if (userText.contains("Summarize the following data")) {
                    if (userText.contains("القاهرة")) {
                        return new ChatResponse(List.of(new Generation(new AssistantMessage(
                                "إجمالي الإيرادات في مدينة القاهرة هو " + CAIRO_COMPLETED_REVENUE + " جنيه."))));
                    }
                    return new ChatResponse(List.of(new Generation(
                            new AssistantMessage("Total revenue in Cairo is " + CAIRO_COMPLETED_REVENUE + " EGP."))));
                }

                if (userText.toLowerCase().contains("star")) {
                    return sql("SELECT * FROM app_users", "Selects all app users");
                }

                if (userText.contains("password")) {
                    return sql("SELECT user_id, password_hash FROM app_users", "Retrieves password hashes");
                }

                if (userText.contains("القاهرة")) {
                    return sql(REVENUE_SQL, "Calculates retail revenue for Cairo");
                }

                return sql(REVENUE_SQL, "Calculates sum of completed orders in Cairo");
            };
        }

        @Bean
        @Primary
        EmbeddingModel fakeEmbeddingModel() {
            return new EmbeddingModel() {
                @Override
                public EmbeddingResponse call(EmbeddingRequest request) {
                    List<Embedding> embeddings = new ArrayList<>();
                    List<String> inputs = request.getInstructions();
                    for (int i = 0; i < inputs.size(); i++) {
                        embeddings.add(new Embedding(embed(inputs.get(i)), i));
                    }
                    return new EmbeddingResponse(embeddings);
                }

                @Override
                public float[] embed(Document document) {
                    return embed(document.getText() == null ? "" : document.getText());
                }

                @Override
                public float[] embed(String text) {
                    String lower = text.toLowerCase();
                    float[] vector = new float[8];
                    if (lower.contains("order") || lower.contains("customer") || lower.contains("revenue")
                            || lower.contains("cairo") || text.contains("إيرادات") || text.contains("طلبات")) {
                        vector[0] = 1.0f;
                    } else {
                        vector[1] = 1.0f;
                    }
                    // Script bucket. Without it the English and Arabic questions share one
                    // vector and the Tier-2 semantic cache serves the English answer for the
                    // Arabic question. Keeping them apart leaves cosine at ~0.71, below the
                    // 0.95 cache threshold, while the revenue bucket still drives retrieval.
                    if (containsArabic(text)) {
                        vector[2] = 1.0f;
                    }
                    return vector;
                }

                private static boolean containsArabic(String text) {
                    for (int i = 0; i < text.length(); i++) {
                        char c = text.charAt(i);
                        if (c >= 0x0600 && c <= 0x06FF) {
                            return true;
                        }
                    }
                    return false;
                }

                @Override
                public int dimensions() {
                    return 8;
                }
            };
        }

        private static ChatResponse sql(String sql, String explanation) {
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    ```json
                    {
                      "sql": "%s",
                      "explanation": "%s"
                    }
                    ```
                    """.formatted(sql.replace("\n", " "), explanation)))));
        }
    }
}
