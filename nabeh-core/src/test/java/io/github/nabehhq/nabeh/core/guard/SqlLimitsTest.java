package io.github.nabehhq.nabeh.core.guard;

import java.util.OptionalLong;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;

import static org.assertj.core.api.Assertions.assertThat;

class SqlLimitsTest {

    @Test
    void readsAPlainLimit() {
        assertThat(SqlLimits.explicitTopLevelLimit("SELECT 1 FROM t LIMIT 42")).isEqualTo(OptionalLong.of(42));
    }

    @Test
    void treatsNoLimitLimitAllAndExpressionsAsUnbounded() {
        assertThat(SqlLimits.explicitTopLevelLimit("SELECT 1 FROM t")).isEmpty();
        assertThat(SqlLimits.explicitTopLevelLimit("SELECT 1 FROM t LIMIT ALL")).isEmpty();
        assertThat(SqlLimits.explicitTopLevelLimit("SELECT 1 FROM t LIMIT 1 + 1")).isEmpty();
    }

    @Test
    void readsASetOperationLimit() {
        assertThat(SqlLimits.explicitTopLevelLimit("SELECT 1 FROM t UNION ALL SELECT 2 FROM t LIMIT 7"))
                .isEqualTo(OptionalLong.of(7));
    }

    @Test
    void appendsAProbeLimitToAPlainSelect() {
        String probed = SqlLimits.withProbeLimit("SELECT id FROM t WHERE id > 3", 1001);

        assertThat(probed).containsIgnoringCase("LIMIT 1001");
        assertThat(probed).containsIgnoringCase("WHERE id > 3");
    }

    @Test
    void replacesLimitAllWithTheProbeLimit() {
        String probed = SqlLimits.withProbeLimit("SELECT id FROM t LIMIT ALL", 1001);

        assertThat(probed).containsIgnoringCase("LIMIT 1001");
        assertThat(probed).doesNotContainIgnoringCase("LIMIT ALL");
    }

    @Test
    void appendsAProbeLimitAfterASetOperation() {
        String probed = SqlLimits.withProbeLimit("SELECT 1 FROM t UNION SELECT 2 FROM t", 1001);

        assertThat(probed).containsIgnoringCase("LIMIT 1001");
    }

    @Test
    void stripsATrailingSemicolon() {
        assertThat(SqlLimits.explicitTopLevelLimit("SELECT 1 FROM t LIMIT 2;")).isEqualTo(OptionalLong.of(2));
    }

    @Test
    void readsALimitOnATopLevelParenthesizedSelect() {
        assertThat(SqlLimits.explicitTopLevelLimit("(SELECT 1 FROM t) LIMIT 5")).isEqualTo(OptionalLong.of(5));
        assertThat(SqlLimits.explicitTopLevelLimit("(SELECT 1 FROM t LIMIT 5)")).isEqualTo(OptionalLong.of(5));
    }

    @Test
    void appendsAProbeLimitToAParenthesizedSelect() {
        assertThat(SqlLimits.withProbeLimit("(SELECT 1 FROM t)", 10)).containsIgnoringCase("LIMIT 10")
                .containsIgnoringCase("SELECT 1 FROM t");
    }

    @Test
    void malformedSqlIsTreatedAsUnbounded() {
        assertThat(SqlLimits.explicitTopLevelLimit("SELECT FROM")).isEmpty();
        assertThat(SqlLimits.withProbeLimit("SELECT FROM", 10)).isEqualTo("SELECT FROM");
    }

    @Test
    void stripsTheTopLevelLimitForCounting() {
        assertThat(SqlLimits.withoutTopLevelLimit("SELECT a FROM t WHERE a > 1 LIMIT 100"))
                .doesNotContainIgnoringCase("LIMIT").containsIgnoringCase("WHERE a > 1");
        assertThat(SqlLimits.withoutTopLevelLimit("SELECT a FROM t UNION SELECT a FROM u LIMIT 7"))
                .doesNotContainIgnoringCase("LIMIT").containsIgnoringCase("UNION");
        assertThat(SqlLimits.withoutTopLevelLimit("SELECT a FROM (SELECT a FROM t LIMIT 5) x LIMIT 10"))
                .containsIgnoringCase("LIMIT 5").doesNotContainIgnoringCase("LIMIT 10");
    }

    @Test
    void stripLimitReturnsNullForMalformedSql() {
        assertThat(SqlLimits.withoutTopLevelLimit("SELECT FROM")).isNull();
    }

    @Test
    void explicitTopLevelLimitHandlesFetchFirstParenthesizedAndSetOps() {
        assertThat(SqlLimits.explicitTopLevelLimit("SELECT 1 FROM t FETCH FIRST 15 ROWS ONLY"))
                .isEqualTo(OptionalLong.of(15));
        assertThat(SqlLimits.explicitTopLevelLimit("(SELECT 1 FROM t) FETCH FIRST 15 ROWS ONLY"))
                .isEqualTo(OptionalLong.of(15));
        assertThat(SqlLimits.explicitTopLevelLimit("(SELECT 1 FROM t FETCH FIRST 15 ROWS ONLY)"))
                .isEqualTo(OptionalLong.of(15));
        assertThat(SqlLimits.explicitTopLevelLimit("SELECT 1 FROM t UNION ALL SELECT 2 FROM t FETCH FIRST 9 ROWS ONLY"))
                .isEqualTo(OptionalLong.of(9));
        assertThat(SqlLimits.explicitTopLevelLimit("SELECT 1 FROM t UNION ALL (SELECT 2 FROM t LIMIT 5)")).isEmpty();
    }

    @Test
    void withoutTopLevelLimitStripsFetchFirstAndParenthesizedLimits() {
        assertThat(SqlLimits.withoutTopLevelLimit("SELECT 1 FROM t FETCH FIRST 15 ROWS ONLY"))
                .doesNotContainIgnoringCase("FETCH");
        assertThat(SqlLimits.withoutTopLevelLimit("(SELECT 1 FROM t) LIMIT 10")).doesNotContainIgnoringCase("LIMIT");
        assertThat(SqlLimits.withoutTopLevelLimit("(SELECT 1 FROM t LIMIT 10)")).doesNotContainIgnoringCase("LIMIT");
        assertThat(SqlLimits.withoutTopLevelLimit("(SELECT 1 FROM t) FETCH FIRST 10 ROWS ONLY"))
                .doesNotContainIgnoringCase("FETCH");
    }

    @Test
    void withProbeLimitReplacesLimitAllAcrossParenthesizedAndSetOps() {
        assertThat(SqlLimits.withProbeLimit("(SELECT 1 FROM t) LIMIT ALL", 50)).containsIgnoringCase("LIMIT 50")
                .doesNotContainIgnoringCase("LIMIT ALL");
        assertThat(SqlLimits.withProbeLimit("(SELECT 1 FROM t LIMIT ALL)", 50)).containsIgnoringCase("LIMIT 50")
                .doesNotContainIgnoringCase("LIMIT ALL");
        assertThat(SqlLimits.withProbeLimit("SELECT 1 FROM t UNION ALL SELECT 2 FROM t LIMIT ALL", 50))
                .containsIgnoringCase("LIMIT 50").doesNotContainIgnoringCase("LIMIT ALL");
    }

    @Test
    void withPaginationAndStrippingHandlesOffsetUnionsAndSubqueries() {
        String paged = SqlLimits.withPagination("SELECT id FROM orders ORDER BY id", 51, 100);
        assertThat(paged).containsIgnoringCase("LIMIT 51").containsIgnoringCase("OFFSET 100");
        assertThat(SqlLimits.explicitTopLevelLimit(paged)).isEqualTo(OptionalLong.of(51));
        assertThat(SqlLimits.explicitTopLevelOffset(paged)).isEqualTo(OptionalLong.of(100));

        String stripped = SqlLimits.withoutTopLevelPagination(paged);
        assertThat(stripped).doesNotContainIgnoringCase("LIMIT").doesNotContainIgnoringCase("OFFSET");

        String unionPaged = SqlLimits.withPagination("SELECT id FROM a UNION ALL SELECT id FROM b", 25, 50);
        assertThat(unionPaged).containsIgnoringCase("LIMIT 25").containsIgnoringCase("OFFSET 50");
        assertThat(SqlLimits.withoutTopLevelPagination(unionPaged)).doesNotContainIgnoringCase("LIMIT")
                .doesNotContainIgnoringCase("OFFSET").containsIgnoringCase("UNION ALL");

        // Subquery LIMIT/OFFSET stays intact while outer LIMIT/OFFSET is stripped
        String nested = "SELECT id FROM (SELECT id FROM t LIMIT 5 OFFSET 10) sub LIMIT 20 OFFSET 40";
        String nestedStripped = SqlLimits.withoutTopLevelPagination(nested);
        assertThat(nestedStripped).containsIgnoringCase("LIMIT 5").doesNotContainIgnoringCase("LIMIT 20")
                .doesNotContainIgnoringCase("OFFSET 40");

        // MySQL LIMIT row_count OFFSET via AST
        String mysqlOffset = "SELECT id FROM t LIMIT 20 OFFSET 60";
        assertThat(SqlLimits.explicitTopLevelOffset(mysqlOffset)).isEqualTo(OptionalLong.of(60));
    }

    @Test
    void detectsExplicitRowLimitInEnglishAndArabicQuestions() {
        LanguagePacks packs = LanguagePacks.loadDefault();
        assertThat(SqlLimits.hasExplicitRowLimit("top 5 customers", packs)).isTrue();
        assertThat(SqlLimits.hasExplicitRowLimit("first 20 orders", packs)).isTrue();
        assertThat(SqlLimits.hasExplicitRowLimit("أعلى 10 عملاء", packs)).isTrue();
        assertThat(SqlLimits.hasExplicitRowLimit("Show all customers", packs)).isFalse();
        assertThat(SqlLimits.hasExplicitRowLimit(null, packs)).isFalse();
    }

    @Test
    void detectsScalarAggregateQueries() {
        assertThat(SqlLimits.isScalarAggregate("SELECT COUNT(*) FROM orders")).isTrue();
        assertThat(SqlLimits.isScalarAggregate("SELECT SUM(total), AVG(total) FROM orders")).isTrue();
        assertThat(SqlLimits.isScalarAggregate("SELECT status, COUNT(*) FROM orders GROUP BY status")).isFalse();
        assertThat(SqlLimits.isScalarAggregate("SELECT id FROM orders")).isFalse();
    }
}
