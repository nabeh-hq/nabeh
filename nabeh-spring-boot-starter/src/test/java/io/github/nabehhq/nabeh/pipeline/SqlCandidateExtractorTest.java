package io.github.nabehhq.nabeh.pipeline;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;

import static org.assertj.core.api.Assertions.assertThat;

class SqlCandidateExtractorTest {

    private SqlCandidateExtractor extractor;

    @BeforeEach
    void setUp() {
        extractor = new SqlCandidateExtractor();
    }

    @Test
    void extract_fromValidJsonDirectly() {
        String json = """
                {
                  "sql": "SELECT id, name FROM users WHERE active = true",
                  "explanation": "Retrieves active users"
                }
                """;

        SqlCandidate candidate = extractor.extract(json, "Show active users");

        assertThat(candidate.sql()).isEqualTo("SELECT id, name FROM users WHERE active = true");
        assertThat(candidate.explanation()).isEqualTo("Retrieves active users");
        assertThat(candidate.detectedLanguage()).isEqualTo("en");
    }

    @Test
    void extract_fromMarkdownJsonFence() {
        String output = """
                Here is the query you asked for:
                ```json
                {
                  "sql": "SELECT COUNT(*) FROM orders WHERE status = 'PAID'",
                  "explanation": "Counts paid orders"
                }
                ```
                Hope this helps!
                """;

        SqlCandidate candidate = extractor.extract(output, "How many paid orders?");

        assertThat(candidate.sql()).isEqualTo("SELECT COUNT(*) FROM orders WHERE status = 'PAID'");
        assertThat(candidate.explanation()).isEqualTo("Counts paid orders");
        assertThat(candidate.detectedLanguage()).isEqualTo("en");
    }

    @Test
    void extract_fromMarkdownSqlFence_pureSql() {
        String output = """
                ```sql
                SELECT order_id, total_amount FROM orders WHERE shipping_city = 'Cairo'
                ```
                """;

        SqlCandidate candidate = extractor.extract(output, "Orders in Cairo");

        assertThat(candidate.sql())
                .isEqualTo("SELECT order_id, total_amount FROM orders WHERE shipping_city = 'Cairo'");
        assertThat(candidate.explanation()).isNull();
        assertThat(candidate.detectedLanguage()).isEqualTo("en");
    }

    @Test
    void extract_fromMarkdownSqlFence_containingJson() {
        String output = """
                ```sql
                {
                  "sql": "SELECT * FROM products WHERE in_stock = 1",
                  "explanation": "In-stock items"
                }
                ```
                """;

        SqlCandidate candidate = extractor.extract(output, "What is in stock?");

        assertThat(candidate.sql()).isEqualTo("SELECT * FROM products WHERE in_stock = 1");
        assertThat(candidate.explanation()).isEqualTo("In-stock items");
        assertThat(candidate.detectedLanguage()).isEqualTo("en");
    }

    @Test
    void extract_fromPlainSelectQuery() {
        String output = "Here is the SQL query:\nSELECT id, amount FROM payments WHERE amount > 500";

        SqlCandidate candidate = extractor.extract(output, "High value payments");

        assertThat(candidate.sql()).isEqualTo("SELECT id, amount FROM payments WHERE amount > 500");
        assertThat(candidate.explanation()).isNull();
        assertThat(candidate.detectedLanguage()).isEqualTo("en");
    }

    @Test
    void extract_fromPlainWithQuery() {
        String output = "Sure, here is your CTE:\nWITH recent AS (SELECT * FROM orders WHERE date > '2026-01-01') SELECT * FROM recent";

        SqlCandidate candidate = extractor.extract(output, "Recent orders");

        assertThat(candidate.sql())
                .isEqualTo("WITH recent AS (SELECT * FROM orders WHERE date > '2026-01-01') SELECT * FROM recent");
        assertThat(candidate.explanation()).isNull();
        assertThat(candidate.detectedLanguage()).isEqualTo("en");
    }

    @Test
    void extract_flattensNewlinesInsideSql() {
        String json = """
                {
                  "sql": "SELECT SUM(total_amount)\\nFROM invoices\\nWHERE status = 'PAID'"
                }
                """;

        SqlCandidate candidate = extractor.extract(json, "What is total freight revenue in Cairo?");

        assertThat(candidate.sql()).isEqualTo("SELECT SUM(total_amount) FROM invoices WHERE status = 'PAID'");
    }

    @Test
    void extract_unescapesBackslashEscapedDoubleQuotes() {
        String output = "SELECT id FROM cities WHERE name = \\\"Cairo\\\"";

        SqlCandidate candidate = extractor.extract(output, "What is total freight revenue in Cairo?");

        assertThat(candidate.sql()).isEqualTo("SELECT id FROM cities WHERE name = \"Cairo\"");
    }

    @Test
    void extract_cleansTrailingSemicolonsAndBackticks() {
        String output = "SELECT * FROM orders;;;```";

        SqlCandidate candidate = extractor.extract(output, "All orders");

        assertThat(candidate.sql()).isEqualTo("SELECT * FROM orders");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { "   ", "\t\n" })
    void extract_nullOrBlankInput_returnsEmptyCandidate(String rawOutput) {
        SqlCandidate candidateEn = extractor.extract(rawOutput, "How many orders?");
        assertThat(candidateEn.sql()).isEmpty();
        assertThat(candidateEn.explanation()).isNull();
        assertThat(candidateEn.detectedLanguage()).isEqualTo("en");

        SqlCandidate candidateAr = extractor.extract(rawOutput, "كم عدد الطلبات؟");
        assertThat(candidateAr.sql()).isEmpty();
        assertThat(candidateAr.explanation()).isNull();
        assertThat(candidateAr.detectedLanguage()).isEqualTo("ar");
    }

    @Test
    void extract_malformedJson_fallsThroughGracefully() {
        String output = """
                ```json
                {
                  "sql": "SELECT 1 FROM dual", broken json
                ```
                """;

        SqlCandidate candidate = extractor.extract(output, "Test query");

        // Should fall through to SELECT ... extractor
        assertThat(candidate.sql()).contains("SELECT 1 FROM dual");
    }

    @Test
    void extract_jsonWithoutOptionalFields_defaultsProperly() {
        String json = """
                {
                  "sql": "SELECT 1"
                }
                """;

        SqlCandidate candidate = extractor.extract(json, "كم عدد المبيعات؟");

        assertThat(candidate.sql()).isEqualTo("SELECT 1");
        assertThat(candidate.explanation()).isNull();
        assertThat(candidate.detectedLanguage()).isEqualTo("ar");
    }

    @Test
    void detectsLanguageViaLanguagePacksScriptDetector() {
        var detector = LanguagePacks.loadDefault().scriptDetector();
        assertThat(detector.containsNonDefaultScript("ما هي الطلبات؟")).isTrue();
        assertThat(detector.containsNonDefaultScript("Show orders في القاهرة")).isTrue();
        assertThat(detector.containsNonDefaultScript("What are the total sales?")).isFalse();
        assertThat(detector.containsNonDefaultScript("12345 !@#$%^&*()")).isFalse();
        assertThat(detector.containsNonDefaultScript(null)).isFalse();
        assertThat(detector.containsNonDefaultScript("")).isFalse();
        assertThat(detector.containsNonDefaultScript("   ")).isFalse();
    }
}
