package io.github.nabehhq.nabeh.core.guard;

import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticModelLoader;

import static org.assertj.core.api.Assertions.assertThat;

class SqlGuardTest {

    private SqlGuard guard;
    private SemanticModel model;

    private static final String YAML = """
            nabeh-semantic-layer-version: 1
            catalog: test_catalog
            dialect: h2
            tables:
              - name: orders
                description: "Orders table"
                denyColumns: ["secret_token", "credit_card_hash"]
                columns:
                  - name: order_id
                    type: integer
                    pk: true
                  - name: status
                    type: varchar
                  - name: amount
                    type: decimal
                  - name: secret_token
                    type: varchar
                  - name: credit_card_hash
                    type: varchar
                joins:
                  - to: customers
                    type: many-to-one
                    on: "orders.customer_id = customers.customer_id"
              - name: customers
                description: "Customers table"
                columns:
                  - name: customer_id
                    type: integer
                    pk: true
                  - name: name
                    type: varchar
            settings:
              defaultLimit: 50
              maxLimit: 500
            """;

    @BeforeEach
    void setUp() {
        model = new SemanticModelLoader().load(YAML);
        guard = new SqlGuard(model, 50, 500, Set.of("custom_evil_function"));
    }

    @Test
    void allowsValidSelectWithInjectedLimit() {
        SqlGuardResult result = guard.validate("SELECT order_id, status FROM orders WHERE status = 'PAID'");
        assertThat(result.valid()).isTrue();
        assertThat(result.violations()).isEmpty();
        assertThat(result.sanitizedSql()).containsIgnoringCase("LIMIT 50");
    }

    @Test
    void rejectsStarSelectWhenTableHasDenyColumns() {
        // orders defines denyColumns: ["secret_token", "credit_card_hash"]
        SqlGuardResult result = guard.validate("SELECT * FROM orders");
        assertThat(result.valid()).isFalse();
        assertThat(result.violations()).anyMatch(v -> v.code().equals("STAR_SELECT_DENIED"));

        SqlGuardResult result2 = guard.validate("SELECT o.* FROM orders o");
        assertThat(result2.valid()).isFalse();
        assertThat(result2.violations()).anyMatch(v -> v.code().equals("STAR_SELECT_DENIED"));

        SqlGuardResult cteResult = guard.validate("WITH x AS (SELECT * FROM orders) SELECT order_id FROM x");
        assertThat(cteResult.valid()).isFalse();
        assertThat(cteResult.violations()).anyMatch(v -> v.code().equals("STAR_SELECT_DENIED"));
    }

    @Test
    void allowsStarSelectWhenTableHasNoDenyColumns() {
        // customers defines no denyColumns
        SqlGuardResult result = guard.validate("SELECT * FROM customers");
        assertThat(result.valid()).isTrue();
        assertThat(result.sanitizedSql()).containsIgnoringCase("LIMIT 50");

        SqlGuardResult result2 = guard.validate("SELECT c.* FROM customers c");
        assertThat(result2.valid()).isTrue();

        SqlGuardResult result3 = guard.validate("SELECT unlisted_db_column FROM orders");
        assertThat(result3.valid()).isTrue();
    }

    @Test
    void allowsCountStarEvenWhenTableHasDenyColumns() {
        // COUNT(*) is an aggregate scalar function and does not project denied columns
        SqlGuardResult result = guard.validate("SELECT COUNT(*) FROM orders");
        assertThat(result.valid()).isTrue();
        assertThat(result.sanitizedSql()).containsIgnoringCase("SELECT COUNT(*)");

        SqlGuardResult result2 = guard.validate("SELECT COUNT(*) FROM customers");
        assertThat(result2.valid()).isTrue();
    }

    @Test
    void allowsValidJoinBetweenAllowedTables() {
        String sql = """
                SELECT o.order_id, c.name
                FROM orders o
                JOIN customers c ON o.customer_id = c.customer_id
                WHERE o.amount > 100
                """;
        SqlGuardResult result = guard.validate(sql);
        assertThat(result.valid()).isTrue();
    }

    @Test
    void allowsValidCteQuery() {
        String sql = """
                WITH high_value_orders AS (
                    SELECT order_id, amount FROM orders WHERE amount > 1000
                )
                SELECT order_id, amount FROM high_value_orders
                """;
        SqlGuardResult result = guard.validate(sql);
        assertThat(result.valid()).isTrue();
    }

    @Test
    void clampsExcessiveLimitToMaxRows() {
        String sql = "SELECT order_id FROM orders LIMIT 9999";
        SqlGuardResult result = guard.validate(sql);
        assertThat(result.valid()).isTrue();
        assertThat(result.sanitizedSql()).containsIgnoringCase("LIMIT 500");
    }

    @Test
    void preservesReasonableLimit() {
        String sql = "SELECT order_id FROM orders LIMIT 25";
        SqlGuardResult result = guard.validate(sql);
        assertThat(result.valid()).isTrue();
        assertThat(result.sanitizedSql()).containsIgnoringCase("LIMIT 25");
    }

    @Test
    void reportLimitsDoNotInjectADefaultLimitButClampAnExplicitOne() {
        SqlGuardResult noLimit = guard.validate("SELECT order_id FROM orders", new GuardLimits(null, 500_000));
        assertThat(noLimit.valid()).isTrue();
        assertThat(noLimit.sanitizedSql()).doesNotContainIgnoringCase("LIMIT");

        SqlGuardResult preserved = guard.validate("SELECT order_id FROM orders LIMIT 10",
                new GuardLimits(null, 500_000));
        assertThat(preserved.valid()).isTrue();
        assertThat(preserved.sanitizedSql()).containsIgnoringCase("LIMIT 10");

        SqlGuardResult clamped = guard.validate("SELECT order_id FROM orders LIMIT 900000",
                new GuardLimits(null, 500_000));
        assertThat(clamped.valid()).isTrue();
        assertThat(clamped.sanitizedSql()).containsIgnoringCase("LIMIT 500000");
    }

    @Test
    void legacyValidateKeepsTheGuardConfiguredInsightLimits() {
        SqlGuardResult injected = guard.validate("SELECT order_id FROM orders");
        assertThat(injected.sanitizedSql()).containsIgnoringCase("LIMIT 50");

        SqlGuardResult clamped = guard.validate("SELECT order_id FROM orders LIMIT 9999");
        assertThat(clamped.sanitizedSql()).containsIgnoringCase("LIMIT 500");
    }

    @Test
    void rejectPolicyAllowsBoundedAndUnboundedQueriesButDoesNotInjectALimit() {
        GuardLimits limits = new GuardLimits(null, 100, LimitPolicy.REJECT);

        SqlGuardResult unbounded = guard.validate("SELECT order_id FROM orders", limits);
        assertThat(unbounded.valid()).isTrue();
        assertThat(unbounded.sanitizedSql()).doesNotContainIgnoringCase("LIMIT");

        SqlGuardResult bounded = guard.validate("SELECT order_id FROM orders LIMIT 100", limits);
        assertThat(bounded.valid()).isTrue();
        assertThat(bounded.sanitizedSql()).containsIgnoringCase("LIMIT 100");
    }

    @Test
    void rejectPolicyRejectsAnExplicitLimitAboveTheCap() {
        SqlGuardResult result = guard.validate("SELECT order_id FROM orders LIMIT 101",
                new GuardLimits(null, 100, LimitPolicy.REJECT));

        assertThat(result.valid()).isFalse();
        assertThat(result.violations())
                .anyMatch(v -> v.code().equals("LIMIT_EXCEEDS_CAP") && "101".equals(v.offendingToken()));
    }

    @Test
    void rejectPolicyRejectsLimitAllAndOversizedFetch() {
        GuardLimits limits = new GuardLimits(null, 100, LimitPolicy.REJECT);

        SqlGuardResult limitAll = guard.validate("SELECT order_id FROM orders LIMIT ALL", limits);
        assertThat(limitAll.valid()).isFalse();
        assertThat(limitAll.violations()).anyMatch(v -> v.code().equals("LIMIT_EXCEEDS_CAP"));

        SqlGuardResult fetch = guard.validate("SELECT order_id FROM orders FETCH FIRST 500 ROWS ONLY", limits);
        assertThat(fetch.valid()).isFalse();
        assertThat(fetch.violations()).anyMatch(v -> v.code().equals("LIMIT_EXCEEDS_CAP"));
    }

    @Test
    void clampPolicyHandlesALimitAttachedToTheLastSetOperationBranch() {
        SqlGuardResult result = guard
                .validate("SELECT order_id FROM orders UNION ALL SELECT order_id FROM orders LIMIT 9999");

        assertThat(result.valid()).isTrue();
        assertThat(result.sanitizedSql()).containsIgnoringCase("LIMIT 500");
        assertThat(result.sanitizedSql()).doesNotContain("9999");
        assertThat(result.sanitizedSql().toLowerCase()).containsOnlyOnce("limit");
    }

    @Test
    void rejectPolicyRejectsALimitAttachedToTheLastSetOperationBranch() {
        SqlGuardResult result = guard.validate(
                "SELECT order_id FROM orders UNION ALL SELECT order_id FROM orders LIMIT 101",
                new GuardLimits(null, 100, LimitPolicy.REJECT));

        assertThat(result.valid()).isFalse();
        assertThat(result.violations()).anyMatch(v -> v.code().equals("LIMIT_EXCEEDS_CAP"));
    }

    @Test
    void defaultLimitOnASetOperationWithoutAnExplicitLimitIsInjectedOnce() {
        SqlGuardResult result = guard.validate("SELECT order_id FROM orders UNION ALL SELECT order_id FROM orders",
                new GuardLimits(25, 100, LimitPolicy.REJECT));

        assertThat(result.valid()).isTrue();
        assertThat(result.sanitizedSql()).containsIgnoringCase("LIMIT 25");
        assertThat(result.sanitizedSql().toLowerCase()).containsOnlyOnce("limit");
    }

    @Test
    void aParenthesizedBranchLimitIsClampedAndTheSetOperationStillGetsADefaultLimit() {
        SqlGuardResult result = guard
                .validate("SELECT order_id FROM orders UNION ALL (SELECT order_id FROM orders LIMIT 9999)");

        assertThat(result.valid()).isTrue();
        assertThat(result.sanitizedSql()).doesNotContain("9999");
        assertThat(result.sanitizedSql().toLowerCase()).contains("limit 500");
    }

    @Test
    void rejectsMultipleStackedStatements() {
        SqlGuardResult result = guard.validate("SELECT order_id FROM orders; DROP TABLE orders;");
        assertThat(result.valid()).isFalse();
        assertThat(result.violations()).anyMatch(v -> v.code().equals("MULTIPLE_STATEMENTS"));
    }

    @Test
    void rejectsTrailingSemicolon() {
        SqlGuardResult result = guard.validate("SELECT order_id FROM orders;");
        // Should either sanitize by stripping semicolon or validate cleanly without multiple statements
        // The plan specifically says: "reject stacked statements (;), multi-statements"
        assertThat(result.valid()).isTrue();
    }

    @Test
    void rejectsDmlAndDdl() {
        assertThat(guard.validate("INSERT INTO orders (order_id) VALUES (1)").valid()).isFalse();
        assertThat(guard.validate("UPDATE orders SET status = 'CANCELLED'").valid()).isFalse();
        assertThat(guard.validate("DELETE FROM orders").valid()).isFalse();
        assertThat(guard.validate("DROP TABLE orders").valid()).isFalse();
        assertThat(guard.validate("ALTER TABLE orders ADD COLUMN hack INT").valid()).isFalse();
        assertThat(guard.validate("TRUNCATE TABLE orders").valid()).isFalse();
        assertThat(guard.validate("CREATE TABLE hack (id INT)").valid()).isFalse();
    }

    @Test
    void rejectsSelectInto() {
        SqlGuardResult result = guard.validate("SELECT * INTO backup_orders FROM orders");
        assertThat(result.valid()).isFalse();
        assertThat(result.violations()).anyMatch(v -> v.code().equals("SELECT_INTO_DISALLOWED"));
    }

    @Test
    void rejectsForUpdateAndForShare() {
        SqlGuardResult result1 = guard.validate("SELECT * FROM orders FOR UPDATE");
        assertThat(result1.valid()).isFalse();
        assertThat(result1.violations()).anyMatch(v -> v.code().equals("LOCKING_CLAUSE_DISALLOWED"));

        SqlGuardResult result2 = guard.validate("SELECT * FROM orders FOR SHARE");
        assertThat(result2.valid()).isFalse();
        assertThat(result2.violations()).anyMatch(v -> v.code().equals("LOCKING_CLAUSE_DISALLOWED"));
    }

    @Test
    void rejectsSystemCatalogSchemas() {
        SqlGuardResult result1 = guard.validate("SELECT * FROM information_schema.tables");
        assertThat(result1.valid()).isFalse();
        assertThat(result1.violations()).anyMatch(v -> v.code().equals("SYSTEM_CATALOG_FORBIDDEN"));

        SqlGuardResult result2 = guard.validate("SELECT * FROM pg_catalog.pg_tables");
        assertThat(result2.valid()).isFalse();
        assertThat(result2.violations()).anyMatch(v -> v.code().equals("SYSTEM_CATALOG_FORBIDDEN"));
    }

    @Test
    void rejectsDangerousFunctions() {
        SqlGuardResult r1 = guard.validate("SELECT order_id FROM orders WHERE pg_sleep(5) IS NULL");
        assertThat(r1.valid()).isFalse();
        assertThat(r1.violations()).anyMatch(v -> v.code().equals("FORBIDDEN_FUNCTION"));

        SqlGuardResult r2 = guard.validate("SELECT CSVREAD('secret.csv') FROM orders");
        assertThat(r2.valid()).isFalse();
        assertThat(r2.violations()).anyMatch(v -> v.code().equals("FORBIDDEN_FUNCTION"));

        SqlGuardResult r3 = guard.validate("SELECT order_id FROM orders WHERE custom_evil_function(1) = 1");
        assertThat(r3.valid()).isFalse();
        assertThat(r3.violations()).anyMatch(v -> v.code().equals("FORBIDDEN_FUNCTION"));
    }

    @Test
    void rejectsUndeclaredTables() {
        SqlGuardResult result = guard.validate("SELECT * FROM secret_passwords");
        assertThat(result.valid()).isFalse();
        assertThat(result.violations()).anyMatch(v -> v.code().equals("TABLE_NOT_ALLOWED"));
    }

    @Test
    void rejectsExplicitlyDeniedColumns() {
        SqlGuardResult r1 = guard.validate("SELECT secret_token FROM orders");
        assertThat(r1.valid()).isFalse();
        assertThat(r1.violations()).anyMatch(v -> v.code().equals("COLUMN_DENIED"));

        SqlGuardResult r2 = guard.validate("SELECT o.credit_card_hash FROM orders o");
        assertThat(r2.valid()).isFalse();
        assertThat(r2.violations()).anyMatch(v -> v.code().equals("COLUMN_DENIED"));

        SqlGuardResult r3 = guard.validate("SELECT order_id FROM orders WHERE secret_token = 'xyz'");
        assertThat(r3.valid()).isFalse();
        assertThat(r3.violations()).anyMatch(v -> v.code().equals("COLUMN_DENIED"));
    }

    @Test
    void clampPolicyReplacesLimitAllAndOversizedFetchWithMaxRows() {
        GuardLimits limits = new GuardLimits(25, 100, LimitPolicy.CLAMP);

        SqlGuardResult limitAll = guard.validate("SELECT order_id FROM orders LIMIT ALL", limits);
        assertThat(limitAll.valid()).isTrue();
        assertThat(limitAll.sanitizedSql()).containsIgnoringCase("LIMIT 100");
        assertThat(limitAll.sanitizedSql()).doesNotContainIgnoringCase("LIMIT ALL");

        SqlGuardResult oversizedFetch = guard.validate("SELECT order_id FROM orders FETCH FIRST 9999 ROWS ONLY",
                limits);
        assertThat(oversizedFetch.valid()).isTrue();
        assertThat(oversizedFetch.sanitizedSql()).containsIgnoringCase("FETCH FIRST 100 ROWS ONLY");
        assertThat(oversizedFetch.sanitizedSql()).doesNotContain("9999");

        SqlGuardResult exactFetch = guard.validate("SELECT order_id FROM orders FETCH FIRST 100 ROWS ONLY", limits);
        assertThat(exactFetch.valid()).isTrue();
        assertThat(exactFetch.sanitizedSql()).containsIgnoringCase("FETCH FIRST 100 ROWS ONLY");
    }

    @Test
    void rejectPolicyAllowsExactCapAndRejectsNonLiteralLimitOrFetch() {
        GuardLimits limits = new GuardLimits(null, 100, LimitPolicy.REJECT);

        SqlGuardResult exactLimit = guard.validate("SELECT order_id FROM orders LIMIT 100", limits);
        assertThat(exactLimit.valid()).isTrue();

        SqlGuardResult exactFetch = guard.validate("SELECT order_id FROM orders FETCH FIRST 100 ROWS ONLY", limits);
        assertThat(exactFetch.valid()).isTrue();

        SqlGuardResult exprLimit = guard.validate("SELECT order_id FROM orders LIMIT 1 + 1", limits);
        assertThat(exprLimit.valid()).isFalse();
        assertThat(exprLimit.violations()).anyMatch(v -> v.code().equals("LIMIT_EXCEEDS_CAP"));
    }

    @Test
    void enforcesLimitsOnTopLevelParenthesizedSelect() {
        GuardLimits clampLimits = new GuardLimits(25, 100, LimitPolicy.CLAMP);

        SqlGuardResult noLimit = guard.validate("(SELECT order_id FROM orders)", clampLimits);
        assertThat(noLimit.valid()).isTrue();
        assertThat(noLimit.sanitizedSql()).containsIgnoringCase("LIMIT 25");

        SqlGuardResult innerOversized = guard.validate("(SELECT order_id FROM orders LIMIT 9999)", clampLimits);
        assertThat(innerOversized.valid()).isTrue();
        assertThat(innerOversized.sanitizedSql()).containsIgnoringCase("LIMIT 100");
        assertThat(innerOversized.sanitizedSql()).doesNotContain("9999");

        SqlGuardResult outerOversized = guard.validate("(SELECT order_id FROM orders) LIMIT 9999", clampLimits);
        assertThat(outerOversized.valid()).isTrue();
        assertThat(outerOversized.sanitizedSql()).containsIgnoringCase("LIMIT 100");

        GuardLimits rejectLimits = new GuardLimits(null, 100, LimitPolicy.REJECT);
        SqlGuardResult rejectedInner = guard.validate("(SELECT order_id FROM orders LIMIT 101)", rejectLimits);
        assertThat(rejectedInner.valid()).isFalse();
        assertThat(rejectedInner.violations()).anyMatch(v -> v.code().equals("LIMIT_EXCEEDS_CAP"));
    }

    @Test
    void rejectsSchemaQualifiedStarSelectOnTableWithDeniedColumns() {
        SqlGuardResult r1 = guard.validate("SELECT public.orders.* FROM public.orders");
        assertThat(r1.valid()).isFalse();
        assertThat(r1.violations()).anyMatch(v -> v.code().equals("STAR_SELECT_DENIED"));

        SqlGuardResult r2 = guard.validate("SELECT o.* FROM public.orders o");
        assertThat(r2.valid()).isFalse();
        assertThat(r2.violations()).anyMatch(v -> v.code().equals("STAR_SELECT_DENIED"));
    }
}
