package io.github.nabehhq.nabeh.core.guard;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SqlLiteralMaskerTest {

    @Test
    void masksStringLiteralsAndKeepsIdentifiers() {
        String masked = SqlLiteralMasker.mask("SELECT name FROM customers WHERE email = 'ahmed@example.com'");
        assertThat(masked).doesNotContain("ahmed@example.com");
        assertThat(masked).contains("customers").contains("email").contains("?");
    }

    @Test
    void masksNumericLiterals() {
        String masked = SqlLiteralMasker.mask("SELECT * FROM orders WHERE amount > 12345 AND ratio = 3.75");
        assertThat(masked).doesNotContain("12345").doesNotContain("3.75");
        assertThat(masked).contains("orders").contains("amount");
    }

    @Test
    void keepsIdentifiersThatContainDigits() {
        String masked = SqlLiteralMasker.mask("SELECT col_2 FROM table1 WHERE col_2 = 7");
        assertThat(masked).contains("table1").contains("col_2");
        assertThat(masked).doesNotContain("= 7");
    }

    @Test
    void masksLimitValue() {
        String masked = SqlLiteralMasker.mask("SELECT id FROM customers LIMIT 10");
        assertThat(masked).doesNotContain("10");
        assertThat(masked).contains("customers");
    }

    @Test
    void stripsLineBreaksFromOutput() {
        String masked = SqlLiteralMasker.mask("SELECT id\nFROM customers\nWHERE name = 'x'");
        assertThat(masked).doesNotContain("\n").doesNotContain("\r");
    }

    @Test
    void fallsBackForUnparseableInput() {
        String masked = SqlLiteralMasker.mask("SELECT 'secret-value FROM ((( broken");
        assertThat(masked).isNotNull();
        assertThat(masked).doesNotContain("\n");
    }

    @Test
    void handlesNullAndBlank() {
        assertThat(SqlLiteralMasker.mask(null)).isNull();
        assertThat(SqlLiteralMasker.mask("   ")).isEqualTo("   ");
    }
}
